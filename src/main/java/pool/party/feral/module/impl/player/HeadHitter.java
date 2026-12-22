// Ported from Adjust (openadjust, github.com/yxzeroo/openadjust), modified for Feral
// Source: module/impl/combat/builder/feature/headhitter/* (HeadHitterFeature + records) on top of BuilderPlacer.
// While sprint jumping forward it predicts where you land and places a block 2 above the landing spot (built from the
// closest wall/floor in up to 4 blocks), so the next jump hits your head and you keep sprint-jump speed.
package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityLivingBase;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.ItemListSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.utility.BuilderPlacer;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;

public class HeadHitter extends Module {
    private final KeySetting holdKey;
    private final ButtonSetting render;
    private final ButtonSetting swing;
    private final ButtonSetting noJumpDelay;
    private final ButtonSetting gridRotations;
    private final ButtonSetting softestFirst = new ButtonSetting("Softest blocks first", true);
    private final ButtonSetting itemBlacklistToggle = new ButtonSetting("Item blacklist", false);
    private final ItemListSetting itemBlacklist = new ItemListSetting("Blacklisted items");

    private final BuilderPlacer placer = new BuilderPlacer();
    private final BuilderPlacer.SlotPicker slots = () -> BuilderPlacer.woolFirstSlot(
            softestFirst.isToggled(), itemBlacklistToggle.isToggled() ? itemBlacklist.getItems() : null);
    private boolean held;
    private boolean checkedEarlyJump;
    private Plan plan;
    private BlockPos target;
    private BlockPos lockedSupport;
    private int offGroundTicks;

    public HeadHitter() {
        super("Head Hitter", Module.category.player);
        this.registerSetting(new DescriptionSetting("Adjust's head hitter, sprint jump forward"));
        this.registerSetting(new DescriptionSetting("Hold key: only builds while held (none = always)"));
        this.registerSetting(this.holdKey = new KeySetting("Hold key", 0));
        this.registerSetting(this.swing = new ButtonSetting("Clientside swing", true));
        this.registerSetting(this.render = new ButtonSetting("Render", true));
        this.registerSetting(this.noJumpDelay = new ButtonSetting("No jump delay", true));
        this.registerSetting(this.gridRotations = new ButtonSetting("Keep movement direction", true));
        registerSetting(softestFirst);
        registerSetting(itemBlacklistToggle);
        registerSetting(itemBlacklist);
    }

    @Override
    public void guiUpdate() {
        itemBlacklist.setVisible(itemBlacklistToggle.isToggled(), this);
    }

    @Override
    public void onEnable() {
        resetBuilder();
    }

    @Override
    public void onDisable() {
        resetBuilder();
    }

    private void resetBuilder() {
        resetPlan();
        placer.reset();
    }

    private void resetPlan() {
        plan = null;
        lockedSupport = null;
        checkedEarlyJump = false;
        target = null;
    }

    private boolean isActive() {
        return holdKey.getKey() == 0 || (mc.screen == null && holdKey.isPressed());
    }

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onPreUpdate(PreUpdateEvent e) {
        if (!Utils.nullCheck()) return;
        if (!isActive()) {
            if (held) resetBuilder();
            held = false;
            placer.idle();
            return;
        }
        held = true;
        offGroundTicks = mc.player.onGround ? 0 : offGroundTicks + 1;
        if (ModuleManager.scaffoldAdjust != null && ModuleManager.scaffoldAdjust.isEnabled()) {
            placer.idle();
            return;
        }
        placer.swing = swing.isToggled();
        target = selectTarget();
        Float grid = gridRotations.isToggled() ? movementYaw() : null;
        placer.tick(target, 0, slots, grid != null ? 8.0F : 4.0F, grid);
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public void onInput(PrePlayerInputEvent e) {
        if (!Utils.nullCheck()) return;
        if (mc.screen != null
                || !isActive()
                || e.getForward() <= 0.0F && !mc.options.forwardKey.isPressed()
                || !mc.player.isSprinting()) {
            resetPlan();
            return;
        }
        e.setJump(true);
        if (mc.player.onGround) {
            // vanilla waits 10 ticks between jumps while jump is held; head hit jumps land after ~3 ticks
            if (noJumpDelay.isToggled()) ((IAccessorEntityLivingBase) mc.player).setJumpTicks(0);
            resetPlan();
        } else if (plan == null && offGroundTicks > 0) {
            boolean early = offGroundTicks < 3;
            if (early && checkedEarlyJump) return;
            if (early) checkedEarlyJump = true;
            Plan candidate = predictPlan(e);
            if (candidate != null && (!early || hasRoofSupport(candidate.roof))) plan = candidate;
        }
    }

    private BlockPos selectTarget() {
        if (plan == null) return null;
        if (!canReplace(plan.roof)) {
            lockedSupport = null;
            return null;
        }
        List<Support> supports = plan.findSupports();
        if (lockedSupport != null) supports.removeIf(s -> s.via != null && !s.via.equals(lockedSupport));
        float[] server = RotationUtils.serverRotations;
        if (target != null && canReplace(target)) {
            for (Support s : supports) {
                if (s.target.equals(target) && BuilderPlacer.findPlacement(target, server, 4.0F) != null) return target;
            }
        }
        Support best = null;
        for (Support s : supports) {
            BuilderPlacer.Placement hit = BuilderPlacer.findPlacement(s.target, server, 4.0F);
            if (hit == null) continue;
            float yaw = MathHelper.wrapDegrees(server[0] - hit.yaw);
            float pitch = server[1] - hit.pitch;
            s.turn = yaw * yaw + pitch * pitch;
            if (best == null || Support.BY_PLACEMENT.compare(s, best) < 0) best = s;
        }
        if (best == null) return null;
        // Stick to the same side of the roof while building a horizontal support.
        if (best.via != null && best.via.getY() == plan.roof.getY()) lockedSupport = best.via;
        return best.target;
    }

    private static Plan predictPlan(PrePlayerInputEvent e) {
        Input input = new Input();
        input.movementForward = Math.signum(e.getForward());
        input.movementSideways = Math.signum(e.getStrafe());
        input.jumping = true;
        SimulatedPlayer sim = SimulatedPlayer.fromClientPlayer(input);
        List<Box> boxes = new ArrayList<>(29);
        boxes.add(sim.getEntityBoundingBox());
        for (int tick = 0; tick < 20; tick++) {
            boolean airborne = !sim.onGround;
            sim.tick();
            boxes.add(sim.getEntityBoundingBox());
            if (airborne && sim.onGround) return planLanding(sim, boxes);
        }
        return null;
    }

    private static Plan planLanding(SimulatedPlayer sim, List<Box> boxes) {
        int landingY = MathHelper.floor(sim.getPos().y);
        Box landingBox = sim.getEntityBoundingBox();
        sim.tick();
        boxes.add(sim.getEntityBoundingBox());
        Vec3d after = sim.getPos();
        BlockPos roof = new BlockPos(after.x, landingY + 2, after.z);
        for (int tick = 0; tick < 7; tick++) {
            sim.tick();
            boxes.add(sim.getEntityBoundingBox());
        }
        Plan original = new Plan(roof, boxes, 0);
        if (!canReplace(roof)) return original;
        boolean originalFits = !blocksStepUp(roof);
        if (originalFits && !original.findSupports().isEmpty()) return original;

        Support best = null;
        for (int x = MathHelper.floor(landingBox.minX); x <= MathHelper.floor(landingBox.maxX - 1.0E-6); x++) {
            double overlapX = Math.min(landingBox.maxX, x + 1.0) - Math.max(landingBox.minX, x);
            if (overlapX < 0.15) continue;
            for (int z = MathHelper.floor(landingBox.minZ); z <= MathHelper.floor(landingBox.maxZ - 1.0E-6); z++) {
                BlockPos pos = new BlockPos(x, roof.getY(), z);
                double overlapZ = Math.min(landingBox.maxZ, z + 1.0) - Math.max(landingBox.minZ, z);
                if (overlapZ < 0.15 || pos.equals(roof) || blocksStepUp(pos) || !canReplace(pos)) continue;
                Plan alternative = new Plan(pos, boxes, overlapX * overlapZ);
                for (Support s : alternative.findSupports()) {
                    if (best == null || Support.BY_ROOF.compare(s, best) < 0) best = s;
                }
            }
        }
        if (best != null) return best.plan;
        return originalFits ? original : null;
    }

    // Leave enough headroom to climb adjacent stairs, slabs and single blocks.
    private static boolean blocksStepUp(BlockPos roof) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockPos ground = new BlockPos(roof.getX() + dx, roof.getY() - 2, roof.getZ() + dz);
                if (hasCollision(ground) && !hasCollision(ground.up())) return true;
            }
        }
        return false;
    }

    private static final class Plan {
        final BlockPos roof;
        final List<Box> movement;
        final double overlap;

        Plan(BlockPos roof, List<Box> movement, double overlap) {
            this.roof = roof;
            this.movement = movement;
            this.overlap = overlap;
        }

        List<Support> findSupports() {
            List<Support> result = new ArrayList<>();
            List<BlockPos> path = new ArrayList<>(4);
            path.add(roof);
            search(path, Double.POSITIVE_INFINITY, result);
            return result;
        }

        private void search(List<BlockPos> path, double clearance, List<Support> result) {
            BlockPos pos = path.get(path.size() - 1);
            for (Direction face : Direction.values()) {
                if (hasCollision(pos.offset(face))) {
                    result.add(new Support(this, path, clearance));
                    break;
                }
            }
            if (path.size() == 4) return;
            // Paths start at the roof and never reverse vertically, so they can only descend.
            for (Direction face : Direction.values()) {
                if (face == Direction.UP) continue;
                BlockPos next = pos.offset(face);
                if (next.getY() < roof.getY() - 2 || path.contains(next) || !canReplace(next)) continue;
                double gap = clearanceTo(BuilderPlacer.blockBox(next));
                if (gap < 0) continue;
                path.add(next);
                search(path, Math.min(clearance, gap), result);
                path.remove(path.size() - 1);
            }
        }

        // Minimum squared distance along the jump, or -1 if this block would obstruct it.
        private double clearanceTo(Box block) {
            double minimum = Double.POSITIVE_INFINITY;
            for (Box box : movement) {
                if (box.grown(0.05, 0.05, 0.05).intersects(block)) return -1;
                double x = Math.max(0.0, Math.max(box.minX - block.maxX, block.minX - box.maxX));
                double y = Math.max(0.0, Math.max(box.minY - block.maxY, block.minY - box.maxY));
                double z = Math.max(0.0, Math.max(box.minZ - block.maxZ, block.minZ - box.maxZ));
                minimum = Math.min(minimum, x * x + y * y + z * z);
            }
            return minimum;
        }
    }

    private static final class Support {
        static final Comparator<Support> BY_PATH =
                Comparator.comparingInt((Support s) -> s.length).thenComparingDouble(s -> -s.clearance);
        static final Comparator<Support> BY_ROOF = BY_PATH.thenComparingDouble(s -> -s.plan.overlap)
                .thenComparingInt(s -> s.plan.roof.getX())
                .thenComparingInt(s -> s.plan.roof.getZ());
        static final Comparator<Support> BY_PLACEMENT = BY_PATH.thenComparingDouble(s -> s.turn)
                .thenComparingInt(s -> s.target.getX())
                .thenComparingInt(s -> s.target.getY())
                .thenComparingInt(s -> s.target.getZ());

        final Plan plan;
        final BlockPos via;
        final BlockPos target;
        final int length;
        final double clearance;
        double turn;

        Support(Plan plan, List<BlockPos> path, double clearance) {
            this.plan = plan;
            length = path.size();
            via = length > 1 ? path.get(1) : null;
            target = path.get(length - 1);
            this.clearance = length > 1 ? clearance : 0;
        }
    }

    private static boolean hasRoofSupport(BlockPos roof) {
        for (Direction facing : Direction.BY_ID_HORIZONTAL) {
            BlockPos neighbor = roof.offset(facing);
            if (!hasCollision(neighbor) || !hasCollision(neighbor.up())) continue;
            for (Direction second : Direction.values()) {
                if (second.getAxis() == facing.getAxis()) continue;
                if (hasCollision(neighbor.offset(second))
                        || hasCollision(neighbor.up().offset(second))) return true;
            }
        }
        return false;
    }

    private static float movementYaw() {
        float yaw = mc.player.yaw;
        float forward = Utils.forwardInput();
        if (forward < 0) yaw += 180;
        return yaw - Utils.strafeInput() * (forward == 0 ? 90 : 45 * forward);
    }

    private static boolean hasCollision(BlockPos pos) {
        BlockState state = mc.world.getBlockState(pos);
        Box box = state.getBlock().getCollisionShape(mc.world, pos, state);
        return box != null && box.maxY - box.minY != 0.0;
    }

    private static boolean canReplace(BlockPos pos) {
        return mc.world.getBlockState(pos).getBlock().canBeReplaced(mc.world, pos);
    }

    @SubscribeEvent
    public void onRenderWorld(RenderWorldLastEvent e) {
        if (!Utils.nullCheck() || !render.isToggled() || plan == null) return;
        if (canReplace(plan.roof)) RenderUtils.renderBlock(plan.roof, 0x3CB33636, true, true);
        if (target != null && !target.equals(plan.roof)) RenderUtils.renderBlock(target, 0x3CB3B336, true, true);
    }
}
