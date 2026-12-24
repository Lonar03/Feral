// Ported from Adjust (openadjust, github.com/yxzeroo/openadjust), modified for Feral
// Source: module/impl/combat/builder/BuilderPlacer.java + util/RotationUtil.findPlacement/getHitVecs.
// Shared by Head Hitter and Bed Defense: picks a block slot, turns toward the placement with a linear step and only
// right clicks when the rotation that gets sent this tick really hits the block face.
package pool.party.feral.utility;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.function.BooleanSupplier;
import net.minecraft.block.Block;
import net.minecraft.block.Blocks;
import net.minecraft.block.FallingBlock;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.entity.Entity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ArmSwingC2SPacket;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import net.minecraft.world.World;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.FMLNetworkEvent.ClientDisconnectionFromServerEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.MinecraftForge;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;

public final class BuilderPlacer {
    private static final Minecraft mc = Minecraft.getInstance();
    private static final Random RANDOM = new Random();
    private static final Direction[] SIDES = Direction.values();
    private static final double[] SAMPLES = {.5, .2, .8, .03, .97};

    public static final class Placement {
        public final BlockPos pos;
        public final Direction facing;
        public final float yaw;
        public final float pitch;
        public final double score;

        Placement(BlockPos pos, Direction facing, float yaw, float pitch) {
            this(pos, facing, yaw, pitch, 0);
        }

        private Placement(BlockPos pos, Direction facing, float yaw, float pitch, double score) {
            this.pos = pos;
            this.facing = facing;
            this.yaw = yaw;
            this.pitch = pitch;
            this.score = score;
        }
    }

    public interface SlotPicker {
        /** @return hotbar slot to place with, or -1 */
        int pick();
    }

    private int waitTicks;
    private final boolean continuousBuild;
    private int originalSlot = -1;
    private int repairSlot = -1;
    private boolean rotating;
    private double speed = 60.0;
    private double smoothingScale = 1;
    private World returnWorld;
    /** Player ticks when the aim had to stay. */
    private int keptAt = -2;

    private float[] sent;

    public boolean swing = true;
    /** placement found this tick (null = target not reachable/visible) */
    public Placement current;

    /** A point that places the block, tried when the normal search finds nothing. */
    public Vec3d hint;

    private BlockPos lastPlaced;

    public BuilderPlacer() {
        this(false);
    }

    public BuilderPlacer(boolean continuousBuild) {
        this.continuousBuild = continuousBuild;
    }

    /**
     * @param gridYaw when set, rotations whose yaw is a multiple of 45 degrees away from it are preferred
     *                (addition: then the movement fix keeps the exact movement direction instead of drifting sideways)
     */
    public boolean tick(BlockPos target, int waitToPlace, SlotPicker slots, float accuracy, Float gridYaw) {
        return this.tick(target, waitToPlace, slots, accuracy, gridYaw, null);
    }

    /** Update the placement once per PreUpdate; returns true only after a successful use. */
    public boolean tick(
            BlockPos target, int waitToPlace, SlotPicker slots, float accuracy, Float gridYaw, BooleanSupplier clear) {
        if (this.keepsAim()) {
            this.pause(target);
            return false;
        }
        boolean cooling = this.waitTicks > 0;
        int slot = target == null ? -1 : slots.pick();
        if (slot < 0) {
            this.pause(target);
            return false;
        }
        float[] server = RotationUtils.serverRotations;
        Placement hit = findPlacement(target, server, accuracy, gridYaw);
        if (hit == null && this.hint != null) hit = this.placementAt(this.hint, target);
        this.current = hit;
        if (hit == null) {
            this.pause(target);
            return false;
        }
        if (cooling) this.waitTicks--;
        this.speed = (waitToPlace >= 1 && waitToPlace <= 3 ? 35.0 - 5.0 * waitToPlace : 60.0)
                + 0.01
                + RANDOM.nextFloat() * 0.04;
        float[] next = step(server, hit.yaw, hit.pitch, this.turnSpeed(target));
        this.send(next);
        if (cooling && waitToPlace >= 1) return false;
        HitResult traced = rayTrace(mc.player.getEyePosition(1), next[0], next[1]);
        return this.place(target, hit, traced, slot, waitToPlace, clear);
    }

    public static double flickSpeed(double smoothing) {
        return 91 - smoothing * .8;
    }

    /** Start a long turn before the jump or bucket click window. */
    public double lineUp(BlockPos target, double smoothing, int lead) {
        float[] look = RotationUtils.getRotationsFromEye(
                mc.player.getEyePosition(1), target.getX() + .5, target.getY(), target.getZ() + .5);
        double speed = flickSpeed(smoothing);
        if (lead > 0
                && Math.hypot(MathHelper.wrapDegrees(look[0] - mc.player.yaw), look[1] - mc.player.pitch)
                        < lead * speed) return -1;
        this.speed = speed;
        this.smoothingScale = 1;
        float[] from = RotationUtils.serverRotations;
        this.turn(look[0], look[1]);
        return Math.abs(MathHelper.wrapDegrees(look[0] - from[0])) / speed;
    }

    /** Re-evaluate the visible faces as we move. Only sneak onto a bed if no ordinary support works. */
    public boolean flick(BlockPos target, double smoothing, int slot) {
        if (this.repairSlot >= 0 && mc.player.inventory.selectedSlot != this.repairSlot) return false;
        if (slot < 0)
            slot = Utils.bestHotbarSlot(
                    BuilderPlacer::isFullBlock,
                    stack -> ((BlockItem) stack.getItem()).getBlock().getMiningTime(mc.world, BlockPos.ORIGIN));
        if (slot < 0 || this.keepsAim()) return false;
        float[] server = RotationUtils.serverRotations;
        ItemStack stack = mc.player.inventory.getItem(slot);
        boolean water = stack.getItem() == Items.WATER_BUCKET;
        Vec3d eyes = mc.player.getEyePosition(1);
        double reach = mc.interactionManager.getReach();
        Placement hit = null;
        Direction bedSide = null;
        for (Direction side : SIDES) {
            BlockPos support = target.offset(side);
            Block block = BlockUtils.getBlock(support);
            if (block == Blocks.BED) {
                bedSide = side;
                continue;
            }
            if (!block.getMaterial().blocksMovement() || block == Blocks.SNOW_LAYER || BlockUtils.isInteractable(block))
                continue;
            Direction face = side.getOpposite();
            if (!water && !BlockUtils.canPlaceBlockOnSide(stack, support, face)) continue;
            Placement candidate = findFace(support, face, eyes, reach, server, null);
            if (candidate != null && (hit == null || candidate.score < hit.score)) hit = candidate;
            if (water && side == Direction.DOWN && hit != null) break;
        }
        if (hit == null && bedSide != null) {
            BlockPos bed = target.offset(bedSide);
            Direction face = bedSide.getOpposite();
            if (water || BlockUtils.canPlaceBlockOnSide(stack, bed, face))
                hit = findFace(bed, face, eyes, reach, server, null);
            if (hit != null) this.holdSneak();
        } else {
            this.releaseSneak();
        }
        if (hit == null) return false;
        this.speed = flickSpeed(smoothing);
        this.smoothingScale = 1;
        this.current = hit;
        // PreUpdate precedes movement. Only click with the last published look, never the next turn.
        HitResult traced =
                water ? rayTrace(eyes, server[0], server[1]) : ghostHandRay(eyes, reach, server[0], server[1]);
        if (hitsFace(traced, hit.pos, hit.facing)) {
            this.send(server);
            if (water && this.pressedSneak && !mc.player.isSneaking()) return true;
            this.repairSlot = slot;
            if (water) {
                this.selectSlot(slot);
                pourWater(stack, traced);
                return true;
            }
            this.place(target, hit, traced, slot, 0, null);
            if (stack.size == 0 && mc.player.inventory.getItem(slot) == stack) mc.player.inventory.setItem(slot, null);
        } else {
            this.send(step(server, hit.yaw, hit.pitch, this.speed));
        }
        return true;
    }

    /** Buckets ray trace again in useItem, using the player's actual angles. */
    public static void pourWater(ItemStack held, HitResult hit) {
        RotationHelper helper = RotationHelper.get();
        helper.beginSwap(mc.player, RotationUtils.serverRotations[0], RotationUtils.serverRotations[1], true);
        try {
            if (!mc.interactionManager.useBlock(mc.player, mc.world, held, hit.getPos(), hit.face, hit.facePos)
                    && mc.interactionManager.useItem(mc.player, mc.world, held)) mc.player.swingArm();
        } finally {
            helper.endSwap(mc.player);
        }
    }

    private void selectSlot(int slot) {
        if (mc.player.inventory.selectedSlot == slot) return;
        if (this.originalSlot == -1) this.originalSlot = mc.player.inventory.selectedSlot;
        mc.player.inventory.selectedSlot = slot;
    }

    private boolean place(
            BlockPos target, Placement hit, HitResult traced, int slot, int waitToPlace, BooleanSupplier clear) {
        if (!hitsFace(traced, hit.pos, hit.facing)) return false;
        Box targetBox = blockBox(target);
        if (!mc.world.isUnobstructed(targetBox, null)) return false;
        if (clear != null && (mc.getCamera() != mc.player || mc.player.vehicle != null)) return false;
        LocalClientPlayerEntity player = mc.player;
        // Let the ordinary movement tick apply sneak before clicking a usable support.
        if (BlockUtils.isInteractable(mc.world.getBlockState(hit.pos).getBlock())) {
            this.holdSneak();
            if (!player.isSneaking()) return false;
        } else {
            this.releaseSneak();
        }
        if (clear != null && !clear.getAsBoolean()) return false;
        this.selectSlot(slot);
        ItemStack held = player.getDisplayItemInHand();
        if (held == null || !(held.getItem() instanceof BlockItem)) {
            return false;
        }
        // Movement prediction is advisory. The native click must never use a stale player box.
        if (clear != null && player.getShape().intersects(targetBox)) return false;
        boolean placed = usePlacement(player, held, traced, this.swing);
        if (placed) {
            if (!this.swing && (!this.continuousBuild || this.repairSlot >= 0)) {
                mc.getNetworkHandler().sendPacket(new ArmSwingC2SPacket());
            }
            this.lastPlaced = target;
        }
        this.waitTicks = waitToPlace;
        return placed;
    }

    private Placement placementAt(Vec3d point, BlockPos target) {
        if (mc.player.getShape().intersects(blockBox(target))) return null;
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        float[] angles = anglesTo(eyes, point);
        HitResult hit = rayTrace(eyes, angles[0], angles[1]);
        return isPlacementHit(hit, target) ? new Placement(hit.getPos(), hit.face, angles[0], angles[1]) : null;
    }

    public static float[] anglesTo(Vec3d eyes, Vec3d point) {
        double dx = point.x - eyes.x, dy = point.y - eyes.y, dz = point.z - eyes.z;
        return new float[] {
            (float) (Math.atan2(dz, dx) * 180.0 / Math.PI - 90.0),
            (float) -(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)) * 180.0 / Math.PI)
        };
    }

    private boolean pressedSneak;

    public void setSmoothingPercent(double percent) {
        this.smoothingScale = Math.max(.05, Math.min(1, 1 - percent / 100));
    }

    private double turnSpeed(BlockPos target) {
        if (!this.continuousBuild || this.lastPlaced == null) return this.speed;
        int gap = Math.abs(target.getX() - this.lastPlaced.getX())
                + Math.abs(target.getY() - this.lastPlaced.getY())
                + Math.abs(target.getZ() - this.lastPlaced.getZ());
        return gap <= 1 ? this.speed : this.speed * this.smoothingScale;
    }

    private void holdSneak() {
        KeyBinding.set(mc.options.sneakKey.getKeyCode(), true);
        this.pressedSneak = true;
    }

    private void releaseSneak() {
        if (this.pressedSneak) {
            KeyBinding.set(mc.options.sneakKey.getKeyCode(), Utils.isBindDown(mc.options.sneakKey));
            this.pressedSneak = false;
        }
    }

    /** Follow the queue head without clicking when it cannot yet be placed. */
    public void pause(BlockPos target) {
        if (this.waitTicks > 0) this.waitTicks--;
        if (!this.continuousBuild) {
            this.idle();
            return;
        }
        this.current = null;
        this.releaseSneak();
        if (target != null) {
            float[] from = RotationUtils.serverRotations;
            float[] to = RotationUtils.getRotations(target);
            this.send(step(from, to[0], to[1], this.turnSpeed(target)));
        } else if (this.rotating) {
            this.send(RotationUtils.serverRotations);
        }
    }

    /** Keep looking where the server last saw you look, until this tick's movement is sent. For before the player update. */
    public void keepAim() {
        this.keptAt = mc.player.ticks;
    }

    private boolean keepsAim() {
        // The player update itself already counts as the next one.
        return mc.player != null && mc.player.ticks - this.keptAt >= 0 && mc.player.ticks - this.keptAt <= 1;
    }

    /** Turn to these angles without placing anything. */
    public void turn(float yaw, float pitch) {
        if (this.waitTicks > 0) this.waitTicks--;
        this.current = null;
        this.releaseSneak();
        this.send(step(RotationUtils.serverRotations, yaw, pitch, this.speed * this.smoothingScale));
    }

    /** Turn towards a point or block without placing anything. */
    public void aim(Vec3d point) {
        float[] angles = anglesTo(mc.player.getEyePosition(1.0F), point);
        this.current = null;
        this.releaseSneak();
        this.send(step(RotationUtils.serverRotations, angles[0], angles[1], this.speed * this.smoothingScale));
    }

    public void aim(BlockPos pos) {
        this.aim(new Vec3d(pos.getX() + .5, pos.getY() + .5, pos.getZ() + .5));
    }

    /** No target: give the slot back and turn back to the camera with the last speed. */
    public void idle() {
        this.yieldToManualInput();
        if (!this.rotating || mc.player == null) {
            return;
        }
        float[] server = RotationUtils.serverRotations;
        float yaw = mc.player.yaw, pitch = mc.player.pitch;
        if (!this.keepsAim()
                && Math.abs(MathHelper.wrapDegrees(server[0] - yaw)) < 1.0F
                && Math.abs(server[1] - pitch) < 1.0F) {
            this.rotating = false;
            return;
        }
        float[] next = step(server, yaw, pitch, this.speed * this.smoothingScale);
        if (!this.keepsAim() && next[0] == server[0] && next[1] == server[1]) {
            this.rotating = false;
        } else {
            this.send(next);
        }
    }

    public void reset() {
        this.endReturn();
        this.releaseSneak();
        this.restoreSlot();
        this.rotating = false;
        this.waitTicks = 0;
        if (this.continuousBuild) this.lastPlaced = null;
        RotationHelper.get().forceMovementFix = false;
    }

    private void restoreSlot() {
        if (this.originalSlot != -1
                && mc.player != null
                && (this.repairSlot < 0 || mc.player.inventory.selectedSlot == this.repairSlot)) {
            mc.player.inventory.selectedSlot = this.originalSlot;
        }
        this.originalSlot = -1;
        this.repairSlot = -1;
    }

    public boolean isRotating() {
        return this.rotating;
    }

    /** Continue only the camera return after the builder has been stopped or unregistered. */
    public void returnToView() {
        this.waitTicks = 0;
        this.lastPlaced = null;
        this.idle();
        if (this.rotating && this.returnWorld == null) {
            this.returnWorld = mc.world;
            MinecraftForge.EVENT_BUS.register(this);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onReturnTick(PreUpdateEvent event) {
        if (this.returnWorld == null || Utils.isLocalPlayerSubUpdate()) return;
        // Stopped this tick, that rotation is our own.
        RotationHelper helper = RotationHelper.get();
        if (this.returnWorld == mc.world
                && helper.isActive()
                && this.sent != null
                && helper.getServerYaw() == this.sent[0]
                && helper.getServerPitch() == this.sent[1]) return;
        if (this.returnWorld != mc.world
                || mc.player == null
                || RotationHelper.get().isActive()) {
            this.rotating = false;
        } else {
            this.idle();
        }
        if (!this.rotating) this.endReturn();
    }

    @SubscribeEvent
    public void onReturnDisconnect(ClientDisconnectionFromServerEvent event) {
        this.rotating = false;
        this.endReturn();
    }

    private void endReturn() {
        if (this.returnWorld != null) {
            this.returnWorld = null;
            MinecraftForge.EVENT_BUS.unregister(this);
        }
    }

    public void refreshManualPick() {
        this.yieldToManualInput();
        if (!this.rotating || mc.getCamera() != mc.player || mc.player.vehicle != null) return;
        RotationHelper helper = RotationHelper.get();
        boolean swap = !helper.isActive();
        if (swap) {
            // Manual input can run before PreUpdate; reuse the last client movement angles sent.
            float[] sent = RotationUtils.serverRotations;
            helper.beginSwap(mc.player, sent[0], sent[1], true);
        }
        try {
            mc.gameRenderer.pick(1);
        } finally {
            if (swap) helper.endSwap(mc.player);
        }
    }

    public void yieldToManualInput() {
        this.current = null;
        this.releaseSneak();
        this.restoreSlot();
    }

    private void send(float[] rotation) {
        if (this.keepsAim()) rotation = RotationUtils.serverRotations;
        this.sent = new float[] {rotation[0], RotationUtils.clampPitch(rotation[1])};
        aimPlacement(rotation);
        this.rotating = true;
    }

    public static void aimPlacement(float[] rotation) {
        RotationHelper helper = RotationHelper.get();
        helper.setRotations(rotation[0], RotationUtils.clampPitch(rotation[1]));
        helper.forceMovementFix = true;
    }

    public static float[] stepTowards(float[] from, float toYaw, float toPitch, double speed) {
        float dx = MathHelper.wrapDegrees(toYaw - from[0]);
        float dy = toPitch - from[1];
        double length = Math.sqrt(dx * dx + dy * dy);
        float yaw, pitch = toPitch;
        if (length > speed) {
            yaw = (float) (from[0] + dx / length * speed);
            pitch = (float) (from[1] + dy / length * speed);
        } else {
            yaw = from[0] + dx;
        }
        return new float[] {yaw, pitch};
    }

    // Adjust: LinearRotationModel + sensitivity GCD
    private static float[] step(float[] from, float toYaw, float toPitch, double speed) {
        float[] next = stepTowards(from, toYaw, toPitch, speed);
        float sensitivity = mc.options.mouseSensitivity * 0.6F + 0.2F;
        double gcd = (double) sensitivity * sensitivity * sensitivity * 8.0 * 0.15F;
        float yaw = (float) (Math.round((next[0] - from[0]) / gcd) * gcd + from[0]);
        float pitch = (float) (Math.round((next[1] - from[1]) / gcd) * gcd + from[1]);
        return new float[] {yaw, MathHelper.clamp(pitch, -90.0F, 90.0F)};
    }

    // ---------------------------------------------------------------- placement search

    /** Adjust: BuilderPlacer.findPlacement + RotationUtil.findPlacement */
    public static Placement findPlacement(BlockPos target, float[] rotation, float accuracy) {
        return findPlacement(target, rotation, accuracy, null);
    }

    public static Placement findPlacement(BlockPos target, float[] rotation, float accuracy, Float gridYaw) {
        Block replaced = mc.world.getBlockState(target).getBlock();
        // canBeReplaced is false for water, but the game does let you place blocks in it.
        if (!replaced.canBeReplaced(mc.world, target) && !replaced.getMaterial().isReplaceable()) {
            return null;
        }
        double reach = mc.interactionManager.getReach();
        if (BlockUtils.dist2PointAABB(mc.player.getCommandSourcePos(), target) >= reach * reach) return null;
        for (Entity entity : mc.world.getEntities(null, blockBox(target))) {
            if (!entity.removed && entity.blocksBuilding) {
                return null;
            }
        }
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        HitResult initial = rayTrace(eyes, rotation[0], rotation[1]);
        if (isPlacementHit(initial, target)
                && !BlockUtils.isInteractable(
                        mc.world.getBlockState(initial.getPos()).getBlock())
                && (gridYaw == null || gridOffset(rotation[0], gridYaw) < 2.0F)) {
            return new Placement(initial.getPos(), initial.face, rotation[0], rotation[1]);
        }
        List<float[]> candidates = new ArrayList<>(); // yaw, pitch, score
        for (Direction facing : SIDES) {
            BlockPos neighbor = target.offset(facing);
            BlockState state = mc.world.getBlockState(neighbor);
            Box nbox = state.getBlock().getCollisionShape(mc.world, neighbor, state);
            if (nbox == null) {
                continue;
            }
            sample(eyes, nbox, accuracy, rotation, gridYaw, candidates);
        }
        candidates.sort(Comparator.comparingDouble(c -> c[2]));
        for (float[] candidate : candidates) {
            HitResult hit = rayTrace(eyes, candidate[0], candidate[1]);
            if (isPlacementHit(hit, target)) {
                return new Placement(hit.getPos(), hit.face, candidate[0], candidate[1]);
            }
        }
        return null;
    }

    public static HitResult ghostHandRay(Vec3d eyes, double reach, float yaw, float pitch) {
        Vec3d look = Utils.getLookVec(yaw, pitch);
        return BlockUtils.traverseBlocksAlongRay(
                eyes, eyes.add(look.x * reach, look.y * reach, look.z * reach), false, false);
    }

    /** Cobweb projects its target onto the face. For repairs prefer a central hit, then try the edges. */
    public static Placement findFace(
            BlockPos support, Direction face, Vec3d eyes, double reach, float[] from, Vec3d center) {
        Box shape = BlockUtils.getBlockSelectionBox(support);
        int dx = face.getOffsetX(), dy = face.getOffsetY(), dz = face.getOffsetZ();
        Placement best = null;
        int width = center == null ? SAMPLES.length : 3;
        for (int i = center == null ? 0 : -1; i < width * width; i++) {
            double u = i < 0 ? 0 : SAMPLES[i / width], v = i < 0 ? 0 : SAMPLES[i % width];
            double x = facePoint(shape.minX, shape.maxX, dx, i < 0 ? center.x : Double.NaN, u);
            double y = facePoint(shape.minY, shape.maxY, dy, i < 0 ? center.y : Double.NaN, dx != 0 ? u : v);
            double z = facePoint(shape.minZ, shape.maxZ, dz, i < 0 ? center.z : Double.NaN, v);
            if ((eyes.x - x) * dx + (eyes.y - y) * dy + (eyes.z - z) * dz <= 0) break;
            Vec3d point = new Vec3d(x, y, z);
            if (eyes.squaredDistanceTo(point) > reach * reach) continue;
            float[] aim = RotationUtils.getRotationsFromEye(eyes, x, y, z);
            aim = RotationUtils.fixRotation(aim[0], aim[1], from[0], from[1]);
            HitResult hit = ghostHandRay(eyes, reach, aim[0], aim[1]);
            if (!hitsFace(hit, support, face)) continue;
            double yaw = MathHelper.wrapDegrees(aim[0] - from[0]), pitch = aim[1] - from[1];
            double score = center == null ? yaw * yaw + pitch * pitch : hit.facePos.squaredDistanceTo(center);
            if (best == null || score < best.score) best = new Placement(support, face, aim[0], aim[1], score);
            if (center == null || i < 0 && point.squaredDistanceTo(hit.facePos) < 1.0E-4) break;
        }
        return best;
    }

    private static double facePoint(double min, double max, int normal, double center, double sample) {
        if (normal != 0) return normal > 0 ? max : min;
        double span = max - min;
        return Double.isNaN(center)
                ? min + span * sample
                : MathHelper.clamp(center, min + span * .02, max - span * .02);
    }

    public static boolean hitsFace(HitResult hit, BlockPos support, Direction face) {
        return hit != null && hit.type == HitResult.Type.BLOCK && hit.face == face && support.equals(hit.getPos());
    }

    public static boolean usePlacement(
            LocalClientPlayerEntity player, ItemStack held, HitResult traced, boolean swing) {
        boolean placed =
                mc.interactionManager.useBlock(player, mc.world, held, traced.getPos(), traced.face, traced.facePos);
        if (placed && swing) player.swingArm();
        return placed;
    }

    public static boolean isPlacementHit(HitResult hit, BlockPos target) {
        return hit != null
                && hit.type == HitResult.Type.BLOCK
                && hit.getPos().offset(hit.face).equals(target);
    }

    private static void sample(
            Vec3d eyes, Box box, float accuracy, float[] rotation, Float gridYaw, List<float[]> out) {
        // A flat collision box gives a zero step and no usable volume to sample.
        if (box.maxX <= box.minX || box.maxY <= box.minY || box.maxZ <= box.minZ) return;
        int steps = Math.max(1, Math.min(8, Math.round(accuracy)));
        double cx = (box.minX + box.maxX) / 2.0;
        double cy = (box.minY + box.maxY) / 2.0;
        double cz = (box.minZ + box.maxZ) / 2.0;
        double scale = 0.95 - (0.05 + (RANDOM.nextDouble() - 0.5) * 0.02);
        double xRadius = (box.maxX - box.minX) * scale / 2.0;
        double yRadius = (box.maxY - box.minY) * scale / 2.0;
        double zRadius = (box.maxZ - box.minZ) * scale / 2.0;
        double xStep = xRadius * 2.0 / steps;
        double yStep = yRadius * 2.0 / steps;
        double zStep = zRadius * 2.0 / steps;
        for (int i = 0; i <= steps; i++) {
            double x = i * xStep - xRadius;
            double px = cx + x, dx = px - eyes.x, xWeight = sampleWeight(px, box.minX, box.maxX);
            for (int j = 0; j <= steps; j++) {
                double y = j * yStep - yRadius;
                double py = cy + y, dy = py - eyes.y, yWeight = sampleWeight(py, box.minY, box.maxY);
                for (int k = 0; k <= steps; k++) {
                    double z = k * zStep - zRadius;
                    double pz = cz + z, dz = pz - eyes.z;
                    double horizontal = Math.sqrt(dx * dx + dz * dz);
                    float yaw = (float) (Math.atan2(dz, dx) * 180.0 / Math.PI - 90.0);
                    float pitch = (float) -(Math.atan2(dy, horizontal) * 180.0 / Math.PI);
                    float dyaw = MathHelper.wrapDegrees(rotation[0] - yaw);
                    double dpitch = rotation[1] - pitch;
                    double score =
                            (dyaw * dyaw + dpitch * dpitch) * xWeight * yWeight * sampleWeight(pz, box.minZ, box.maxZ);
                    if (gridYaw != null) {
                        float off = gridOffset(yaw, gridYaw);
                        score += off * off * 40.0;
                    }
                    out.add(new float[] {yaw, pitch, (float) score});
                }
            }
        }
    }

    private static double sampleWeight(double point, double min, double max) {
        double value = Math.abs((point - min) / (max - min));
        return value == 0.0 || value == 1.0 ? 1.0 : 1.0 + (1.0 - Math.abs(0.5 - value) * 2.0) * 0.05;
    }

    /** angular distance of yaw to the nearest multiple of 45 degrees away from base */
    public static float gridOffset(float yaw, float base) {
        float rel = MathHelper.wrapDegrees(yaw - base);
        float snapped = Math.round(rel / 45.0F) * 45.0F;
        return Math.abs(rel - snapped);
    }

    public static HitResult rayTrace(Vec3d eyes, float yaw, float pitch) {
        double reach = mc.interactionManager.getReach();
        Vec3d look = RotationUtils.getVectorForRotation(pitch, yaw);
        Vec3d end = eyes.add(look.x * reach, look.y * reach, look.z * reach);
        return mc.world.rayTrace(eyes, end, false, false, true);
    }

    public static Box blockBox(BlockPos pos) {
        return new Box(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0);
    }

    // ---------------------------------------------------------------- block slots

    public static boolean isFullBlock(ItemStack stack) {
        if (stack == null || stack.size <= 0 || !(stack.getItem() instanceof BlockItem)) {
            return false;
        }
        Block block = ((BlockItem) stack.getItem()).getBlock();
        if (block instanceof FallingBlock
                || block == Blocks.TNT
                || BlockUtils.isInteractable(block)
                || !block.isCube()) {
            return false;
        }
        return block.getMaxY() - block.getMinY() == 1.0
                && block.getMaxX() - block.getMinX() == 1.0
                && block.getMaxZ() - block.getMinZ() == 1.0;
    }

    public static int woolFirstSlot(boolean softestFirst, List<String> blacklist) {
        return Utils.bestHotbarSlot(
                stack -> isFullBlock(stack) && !ItemSearchIndex.matches(blacklist, stack), stack -> {
                    Block block = ((BlockItem) stack.getItem()).getBlock();
                    if (block == Blocks.WOOL) return Double.POSITIVE_INFINITY;
                    float hardness = block.getMiningTime(mc.world, BlockPos.ORIGIN);
                    return softestFirst ? -hardness : hardness;
                });
    }
}
