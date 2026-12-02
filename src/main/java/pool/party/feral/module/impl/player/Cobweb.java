package pool.party.feral.module.impl.player;

import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import pool.party.feral.Feral;
import pool.party.feral.event.AttackEvent;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.PreAttackEvent;
import pool.party.feral.event.PrePlayerInteractEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.event.RightClickMouseEvent;
import pool.party.feral.event.UseItemEvent;
import pool.party.feral.helper.KeyInputTracker;
import pool.party.feral.helper.PlayerLeadTracker;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorKeyBinding;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.MouseEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.WorldEvent.Unload;
import pool.party.feral.utility.BlockUtils;
import pool.party.feral.utility.BuilderPlacer;
import pool.party.feral.utility.CombatTargeting;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.Utils;

public final class Cobweb extends Module {
    private static final Direction[] SIDES = Direction.values();
    private static final double[] SAMPLES = {.5, .2, .8};
    private final ButtonSetting teammates, enemy, invisible;
    private final SliderSetting smoothing, predict, fov;
    private final PlayerLeadTracker leads = new PlayerLeadTracker();
    private boolean tracking;
    private Placement pending;
    private LocalClientPlayerEntity aimPlayer;
    private float[] aim;
    private boolean returning;

    public Cobweb() {
        super("Cobweb", Module.category.player);
        GroupSetting targets = new GroupSetting("Targets");
        this.registerSetting(targets);
        this.registerSetting(this.teammates = new ButtonSetting(targets, "Teammates", false));
        this.registerSetting(this.enemy = new ButtonSetting(targets, "Enemy", true));
        this.registerSetting(this.invisible = new ButtonSetting(targets, "Invisible", false));
        this.registerSetting(this.smoothing = new SliderSetting("Smoothing", "%", 90, 0, 100, 1));
        this.registerSetting(this.predict = new SliderSetting("Predict", " ticks", 2, 0, 10, .5));
        this.registerSetting(this.fov = new SliderSetting("FOV", "°", 180, 0, 360, 1));
    }

    @Override
    public void onDisable() {
        this.clearSession();
    }

    @SubscribeEvent
    public void onWorldUnload(Unload event) {
        if (event.world == mc.world) this.clearSession();
    }

    private void clearSession() {
        this.resetAim();
        this.leads.reset();
        this.tracking = false;
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onReceivePacket(ReceivePacketEvent event) {
        if (this.predict.getInput() > 0) this.leads.onPacket(event.getPacket());
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onClientRotation(ClientRotationEvent event) {
        this.pending = null;
        double ticks = this.predict.getInput();
        if (ticks > 0) this.leads.tick();
        else if (this.tracking) this.leads.reset();
        this.tracking = ticks > 0;

        LocalClientPlayerEntity player = mc.player;
        if (event.scriptRotations || event.yaw != null || event.pitch != null || !canRotate(player)) {
            this.resetAim();
            return;
        }
        if (this.aimPlayer != player) this.resetAim();
        float[] from = RotationUtils.serverRotations;
        ItemStack held = player.getDisplayItemInHand();
        Placement plan =
                !this.returning && isWeb(held) && canClick(player) ? this.findTarget(player, held, ticks, from) : null;

        if (plan == null && this.aim == null) return;
        this.returning = plan == null;
        float yaw = this.returning ? player.yaw : plan.aim[0];
        float pitch = this.returning ? player.pitch : plan.aim[1];
        double smooth = this.smoothing.getInput();
        float limit = smooth == 0 ? Float.POSITIVE_INFINITY : (float) (101 - smooth);
        float[] step = RotationUtils.stepRotation(from[0], from[1], yaw, pitch, limit);
        if (this.returning
                && Math.abs(MathHelper.wrapDegrees(step[0] - yaw)) < .5F
                && Math.abs(step[1] - pitch) < .5F) {
            this.resetAim();
            return;
        }
        this.aim = RotationUtils.fixRotation(step[0], step[1], from[0], from[1]);
        this.aimPlayer = player;
        // As in Clutch, only queue a click once the stepped aim hits the planned face.
        if (plan != null && Clutch.withinPlacementTolerance(this.aim, Clutch.DEFAULT_ROTATION_TOLERANCE)) {
            HitResult hit = ghostHandRay(
                    player.getEyePosition(1.0F), mc.interactionManager.getReach(), this.aim[0], this.aim[1]);
            if (plan.hits(hit)) this.pending = plan;
        }
        event.claimExactRotations(this.aim[0], this.aim[1], false);
        RotationHelper.get().forceMovementFix = true;
        if (this.ownsClicks()) suppressClickBindings();
    }

    private void resetAim() {
        if (this.aim != null && Utils.tabbedIn() && !otherPlacementActive()) {
            restoreClickBinding(mc.options.attackKey);
            restoreClickBinding(mc.options.useKey);
        }
        this.pending = null;
        this.aimPlayer = null;
        this.aim = null;
        this.returning = false;
    }

    private boolean ownsClicks() {
        return this.aim != null && this.aimPlayer == mc.player && Utils.tabbedIn();
    }

    public static boolean blocksClicks() {
        Cobweb cobweb = (Cobweb) ModuleManager.getModule(Cobweb.class);
        return cobweb != null && cobweb.isEnabled() && cobweb.ownsClicks();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onMouse(MouseEvent event) {
        if (event.button >= 0 && this.ownsClicks()) {
            int key = event.button - 100;
            if (key == mc.options.attackKey.getKeyCode() || key == mc.options.useKey.getKeyCode()) {
                event.setCanceled(true);
            }
        }
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onPreAttack(PreAttackEvent event) {
        if (this.ownsClicks()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onAttack(AttackEvent event) {
        if (event.attacker == mc.player && this.ownsClicks()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onRightClick(RightClickMouseEvent event) {
        if (this.ownsClicks()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.FIRST)
    public void onUseItem(UseItemEvent event) {
        if (this.ownsClicks()) event.setCanceled(true);
    }

    @SubscribeEvent(priority = EventPriority.LAST)
    public void onPrePlayerInteract(PrePlayerInteractEvent event) {
        // Clear keyboard and synthetic clicks queued after the rotation event.
        if (this.ownsClicks()) suppressClickBindings();
    }

    private static void suppressClickBindings() {
        suppressClickBinding(mc.options.attackKey);
        suppressClickBinding(mc.options.useKey);
    }

    private static void suppressClickBinding(KeyBinding key) {
        IAccessorKeyBinding binding = (IAccessorKeyBinding) key;
        binding.setPressed(false);
        binding.setPressTime(0);
    }

    private static void restoreClickBinding(KeyBinding key) {
        ((IAccessorKeyBinding) key).setPressed(KeyInputTracker.isPhysicallyDown(key.getKeyCode()));
    }

    @SubscribeEvent
    public void onPreUpdate(PreUpdateEvent event) {
        Placement plan = this.pending;
        this.pending = null;
        LocalClientPlayerEntity player = mc.player;
        if (plan == null
                || player != this.aimPlayer
                || !canRotate(player)
                || !canClick(player)
                || !this.eligible(plan.target)) return;

        RotationHelper rotations = RotationHelper.get();
        Float yaw = rotations.getServerYaw();
        Float pitch = rotations.getServerPitch();
        if (yaw == null || pitch == null || yaw != this.aim[0] || pitch != this.aim[1]) return;

        int slot = player.inventory.selectedSlot;
        ItemStack held = player.getDisplayItemInHand();
        if (!isWeb(held)) return;

        double reach = mc.interactionManager.getReach(), reachSq = reach * reach;
        Vec3d eyes = player.getEyePosition(1.0F);
        Box targetBox = plan.target.getShape();
        Vec3d center = center(targetBox);
        if (distanceSq(targetBox, eyes) > reachSq
                || !this.inFov(eyes, center)
                || inWeb(center)
                || inWeb(plan.center)
                || !validDestination(player, eyes, reachSq, plan.destination)
                || !canPlace(plan.support, plan.face, held)) return;
        HitResult hit = ghostHandRay(eyes, reach, yaw, pitch);
        if (!plan.hits(hit)) return;

        this.returning = BuilderPlacer.usePlacement(player, held, hit, true);
        if (held.size == 0 && player.inventory.getItem(slot) == held) {
            player.inventory.setItem(slot, null);
        }
    }

    private Placement findTarget(LocalClientPlayerEntity player, ItemStack held, double ticks, float[] from) {
        Vec3d eyes = player.getEyePosition(1.0F);
        double reach = mc.interactionManager.getReach(), reachSq = reach * reach;
        Placement best = null;
        double nearest = reachSq;
        for (PlayerEntity target : mc.world.players) {
            if (!this.eligible(target)) continue;
            Box box = target.getShape();
            Vec3d center = center(box);
            if (distanceSq(box, eyes) > reachSq || !this.inFov(eyes, center) || inWeb(center)) continue;
            Vec3d lead = ticks > 0 ? this.leads.lead(target, ticks) : null;
            if (lead != null) box = box.moved(lead.x, lead.y, lead.z);
            double distance = distanceSq(box, eyes);
            if (distance > nearest) continue;
            Placement placement = findPlacement(player, target, box, eyes, reach, from, held);
            if (placement != null) {
                best = placement;
                nearest = distance;
            }
        }
        return best;
    }

    private boolean eligible(PlayerEntity target) {
        return CombatTargeting.isTrackablePlayer(target, false)
                && target.world == mc.world
                && !target.isSpectator()
                && target.getHealth() > 0
                && (this.invisible.isToggled() || !target.isInvisible())
                && (Utils.isTeammate(target) ? this.teammates.isToggled() : this.enemy.isToggled());
    }

    private static boolean canRotate(LocalClientPlayerEntity player) {
        return player != null
                && mc.world != null
                && mc.interactionManager != null
                && mc.getCamera() == player
                && player.isAlive()
                && !player.isSpectator()
                && !player.isRiding()
                && !otherPlacementActive();
    }

    private static boolean otherPlacementActive() {
        Clutch clutch = (Clutch) ModuleManager.getModule(Clutch.class);
        return Scaffold.ownsPlacement() || clutch != null && clutch.isActiveWindow();
    }

    private boolean canClick(LocalClientPlayerEntity player) {
        return Utils.tabbedIn()
                && player.abilities.canModifyWorld
                && !player.hasItemInUse()
                && (this.aim != null || !mc.options.useKey.isPressed() && !mc.options.attackKey.isPressed())
                && !mc.interactionManager.isMiningBlock()
                && (Feral.lagHandler == null || !Feral.lagHandler.isBuffering());
    }

    private static boolean isWeb(ItemStack stack) {
        return stack != null
                && stack.size > 0
                && stack.getItem() instanceof BlockItem
                && ((BlockItem) stack.getItem()).getBlock() == Blocks.WEB;
    }

    private static boolean inWeb(Vec3d point) {
        BlockPos pos = new BlockPos(point.x, point.y, point.z);
        return mc.world.isChunkLoaded(pos, false) && BlockUtils.getBlock(pos) == Blocks.WEB;
    }

    private static Vec3d center(Box box) {
        return new Vec3d((box.minX + box.maxX) * .5, (box.minY + box.maxY) * .5, (box.minZ + box.maxZ) * .5);
    }

    private static double distanceSq(Box box, Vec3d point) {
        return point.squaredDistanceTo(RotationUtils.closestPointOnAabb(box, point));
    }

    private boolean inFov(Vec3d eyes, Vec3d center) {
        double angle = this.fov.getInput();
        if (angle >= 360) return true;
        Vec3d delta = center.subtract(eyes);
        Vec3d look = RotationUtils.getVectorForRotation(mc.player.pitch, mc.player.yaw);
        double length = Math.sqrt(delta.dot(delta) * look.dot(look));
        return length > 0 && delta.dot(look) >= Math.cos(Math.toRadians(angle * .5)) * length;
    }

    private static boolean loaded(BlockPos pos) {
        return pos.getY() >= 0
                && pos.getY() < 256
                && mc.world.isChunkLoaded(pos, false)
                && mc.world.getWorldBorder().contains(pos);
    }

    private static boolean validDestination(LocalClientPlayerEntity player, Vec3d eyes, double reachSq, BlockPos pos) {
        return BlockUtils.dist2PointAABB(eyes, pos) <= reachSq
                && loaded(pos)
                && BlockUtils.getBlock(pos).canBeReplaced(mc.world, pos)
                && !player.getShape().intersects(BuilderPlacer.blockBox(pos));
    }

    private static boolean canPlace(BlockPos support, Direction face, ItemStack web) {
        if (!loaded(support)) return false;
        Block block = BlockUtils.getBlock(support);
        return block != Blocks.SNOW_LAYER
                && block.getMaterial().blocksMovement()
                && !block.canBeReplaced(mc.world, support)
                && (mc.player.isSneaking() || !BlockUtils.isInteractable(block))
                && BlockUtils.canPlaceBlockOnSide(web, support, face);
    }

    private static HitResult ghostHandRay(Vec3d eyes, double reach, float yaw, float pitch) {
        Vec3d look = Utils.getLookVec(yaw, pitch);
        Vec3d end = eyes.add(look.x * reach, look.y * reach, look.z * reach);
        return BlockUtils.traverseBlocksAlongRay(eyes, end, false, false);
    }

    private static Placement findPlacement(
            LocalClientPlayerEntity player,
            PlayerEntity target,
            Box box,
            Vec3d eyes,
            double reach,
            float[] from,
            ItemStack web) {
        Vec3d center = center(box);
        if (inWeb(center)) return null;
        Placement best = null;
        double bestScore = Double.POSITIVE_INFINITY, reachSq = reach * reach;
        BlockPos min = new BlockPos(box.minX, box.minY, box.minZ);
        BlockPos max = new BlockPos(Math.nextDown(box.maxX), Math.nextDown(box.maxY), Math.nextDown(box.maxZ));
        for (BlockPos destination : BlockPos.iterateRegionMutable(min, max)) {
            if (!validDestination(player, eyes, reachSq, destination)) continue;
            for (Direction side : SIDES) {
                BlockPos support = destination.offset(side);
                Direction face = side.getOpposite();
                if (!canPlace(support, face, web)) continue;
                Box shape = BlockUtils.getBlockSelectionBox(support);
                int dx = face.getOffsetX(), dy = face.getOffsetY(), dz = face.getOffsetZ();
                for (int i = -1; i < SAMPLES.length * SAMPLES.length; i++) {
                    // First project the center onto the face; then try a small grid for partial blocks/occlusion.
                    double u = i < 0 ? 0 : SAMPLES[i / SAMPLES.length];
                    double v = i < 0 ? 0 : SAMPLES[i % SAMPLES.length];
                    double x = facePoint(shape.minX, shape.maxX, dx, center.x, i < 0, u);
                    double y = facePoint(shape.minY, shape.maxY, dy, center.y, i < 0, dx != 0 ? u : v);
                    double z = facePoint(shape.minZ, shape.maxZ, dz, center.z, i < 0, v);
                    if ((eyes.x - x) * dx + (eyes.y - y) * dy + (eyes.z - z) * dz <= 0) break;
                    Vec3d point = new Vec3d(x, y, z);
                    if (eyes.squaredDistanceTo(point) > reachSq) continue;
                    float[] aim = RotationUtils.getRotationsFromEye(eyes, x, y, z);
                    aim = RotationUtils.fixRotation(aim[0], aim[1], from[0], from[1]);
                    HitResult hit = ghostHandRay(eyes, reach, aim[0], aim[1]);
                    if (!BuilderPlacer.hitsFace(hit, support, face)) continue;
                    double score = hit.facePos.squaredDistanceTo(center);
                    if (score < bestScore) {
                        bestScore = score;
                        best = new Placement(target, support, face, center, aim);
                    }
                    if (i < 0 && point.squaredDistanceTo(hit.facePos) < 1.0E-4) break;
                }
            }
        }
        return best;
    }

    private static double facePoint(double min, double max, int normal, double center, boolean closest, double sample) {
        if (normal != 0) return normal > 0 ? max : min;
        double span = max - min;
        return closest ? MathHelper.clamp(center, min + span * .02, max - span * .02) : min + span * sample;
    }

    private static final class Placement {
        final PlayerEntity target;
        final BlockPos support, destination;
        final Direction face;
        final Vec3d center;
        final float[] aim;

        Placement(PlayerEntity target, BlockPos support, Direction face, Vec3d center, float[] aim) {
            this.target = target;
            this.support = support;
            this.destination = support.offset(face);
            this.face = face;
            this.center = center;
            this.aim = aim;
        }

        boolean hits(HitResult hit) {
            return BuilderPlacer.hitsFace(hit, this.support, this.face);
        }
    }
}
