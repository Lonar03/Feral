package pool.party.feral.module.impl.player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Blocks;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorPlayerControllerMP;
import pool.party.feral.utility.BuilderPlacer;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;

/**
 * Does what Water Helper shows: walks to a spot where the next block can be seen and reached, then places it, breaks it
 * or empties the bucket. Every step is tried on a simulated player first, so it only sneaks where it would fall.
 */
final class WaterBuilder {
    static final int PLACE = 0, BREAK = 1, WATER = 2;

    private static final Minecraft mc = Minecraft.getInstance();
    private static final int FORWARD = 1, BACK = 2, LEFT = 4, RIGHT = 8, JUMP = 16;
    static final int SNEAK = 64;
    private static final int[] DIRECTIONS = {
        0, FORWARD, BACK, LEFT, RIGHT, FORWARD | LEFT, FORWARD | RIGHT, BACK | LEFT, BACK | RIGHT
    };
    /** Clockwise from straight ahead. */
    private static final int[] AROUND = {
        FORWARD, FORWARD | RIGHT, RIGHT, BACK | RIGHT, BACK, BACK | LEFT, LEFT, FORWARD | LEFT
    };

    private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int RANGE = 26;
    /** Ticks to keep sneaking while breaking, instead of tapping it. */
    private static final int HOLD_SNEAK = 20;
    /** As far as the middle of the player can hang over an edge while sneaking. */
    private static final double OVERHANG = .72;

    private static final double[] SAMPLES = {.5, .15, .85};
    private static final double GAP_COST = 5, WET_GAP_COST = 14, DROP_COST = 8, RISK_COST = 40;

    private final BuilderPlacer placer = new BuilderPlacer(true);
    private Job job;
    private List<Point> path = Collections.emptyList();
    private BlockPos lastSafe;
    private int steadyTicks;
    private Point anchor, rest;
    private boolean wetAnchor;
    private int leapKeys, failures;
    /** Spots that didn't work out since the last block that did. */
    private final List<Job> failed = new ArrayList<>();

    private int step, stalled, keys, sneakTicks, waterCooldown, lost, airTicks, dryTicks;
    private double closest;
    private BlockPos mining;
    private boolean started, minedWet;
    private int slowTicks;
    private Rise rise;
    /** The way the staircase goes and the look that fits it: the same one for every step. */
    private Direction lookFor;

    private float[] stairLook;
    /** The side it's bridging to and how far from straight it looks, the same until it turns to another side. */
    private float bridgeSide = Float.NaN, bridgeOffset;
    /** Didn't work out, those are placed the normal way. */
    private final Set<BlockPos> failedRises = new HashSet<>();

    private int savedSlot = -1;
    private boolean jumping;

    /** One step of a staircase: {@code top} goes on {@code base}, which may have to be placed against {@code from} first. */
    private static final class Rise {
        final BlockPos from, base, top;
        /** Where the staircase goes on after this. */
        final Direction next;
        /** Ticks in the air before placing the top one. */
        final int wait = ThreadLocalRandom.current().nextInt(3, 6);

        int ticks;

        Rise(BlockPos from, BlockPos base, Direction next) {
            this.from = from;
            this.base = base;
            this.top = base.add(0, 1, 0);
            this.next = next;
        }
    }

    /** What has to happen: one block and from where. */
    private static final class Job {
        final int kind;
        final BlockPos pos;
        final Point stand;
        /** Yaw and pitch that work from the stand, so it already looks the right way while walking there. */
        float[] look;
        /** Ticks it has been trying to place this one from a spot where it can be seen. */
        int tries;
        /** Only walks there, the staircase starts from that spot. */
        boolean stairs;

        Job(int kind, BlockPos pos, Point stand) {
            this.kind = kind;
            this.pos = pos;
            this.stand = stand;
        }
    }

    private static final class Point {
        final double x, y, z;
        final boolean edge, jump;
        /** Half the width to count on: less for a planned spot, the current pushes you around a bit. */
        double half = .2;

        Point(double x, double y, double z, boolean edge, boolean jump) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.edge = edge;
            this.jump = jump;
            if (edge) this.half = .29;
        }

        Box box() {
            return new Box(this.x - .3, this.y, this.z - .3, this.x + .3, this.y + 1.8, this.z + .3);
        }

        Vec3d eyes() {
            return new Vec3d(this.x, this.y + (this.edge ? 1.54 : 1.62), this.z);
        }
    }

    private static final class Node {
        final BlockPos feet;
        final Node previous;
        final double cost;
        final boolean jump;

        Node(BlockPos feet, Node previous, double cost, boolean jump) {
            this.feet = feet;
            this.previous = previous;
            this.cost = cost;
            this.jump = jump;
        }
    }

    boolean busy() {
        return this.savedSlot != -1;
    }

    /** Can't get to any of the blocks for a while. */
    boolean stuck() {
        return this.lost > 60 || this.failures > 10;
    }

    void stop() {
        if (this.savedSlot == -1) return;
        this.stopMining();
        if (mc.player == null) this.placer.reset();
        else {
            this.placer.returnToView();
            mc.player.inventory.selectedSlot = this.savedSlot;
        }
        this.savedSlot = -1;
        this.failed.clear();
        this.failedRises.clear();
        this.rise = null;
        this.lookFor = null;
        this.forget();
        this.lost = this.failures = this.sneakTicks = this.waterCooldown = 0;
    }

    private void forget() {
        this.job = null;
        this.path = Collections.emptyList();
        this.keys = 0;
        this.jumping = false;
    }

    private void fail() {
        this.failures++;
        this.failed.add(this.job);
        this.forget();
    }

    /**
     * @param blocks what to do now
     * @param stairs the blocks of a staircase, also the ones that can't be placed yet
     * @param home blocks to stay connected to while breaking, so it never cuts off its own way back
     */
    void tick(int kind, Collection<BlockPos> blocks, Set<BlockPos> stairs, Predicate<BlockPos> home, int delay) {
        if (this.savedSlot == -1) {
            this.placer.reset();
            this.savedSlot = mc.player.inventory.selectedSlot;
        }
        this.keys = 0;
        if (this.waterCooldown > 0) this.waterCooldown--;
        if (this.sneakTicks > 0) this.sneakTicks--;
        this.airTicks = mc.player.onGround ? 0 : this.airTicks + 1;
        this.dryTicks = nearWater(mc.player.getEyePosition(1.0F)) ? 0 : this.dryTicks + 1;
        if (this.job != null && (this.job.kind != kind || !blocks.contains(this.job.pos))) {
            this.forget();
            this.failed.clear();
            this.failures = 0;
        }

        if (kind != PLACE) this.rise = null;
        else if (this.climb(stairs, delay)) return;
        if (this.job == null && (mc.player.onGround || mc.player.isInWater())) {
            if (kind != PLACE || !this.planStairs(stairs, blocks)) this.plan(kind, blocks, home);
        }
        if (this.job == null) {
            this.stopMining();
            if (!blocks.isEmpty()) this.lost++;
            // Only for a moment, like while dropping down: keep looking the same way.
            this.placer.pause(this.lost < 20 ? null : blocks.iterator().next());
            // Don't let the current take you along while waiting.
            if (!mc.player.isInWater()) this.rest = null;
            else if (this.rest == null) {
                BlockPos cell = this.standingCell();
                if (cell != null) this.rest = center(new Node(cell, null, 0, false));
            }
            this.steer(this.rest);
            return;
        }
        this.rest = null;
        this.lost = 0;
        Job before = this.job;
        BlockPos pos = this.job.pos;
        boolean here;
        if (kind == PLACE) {
            this.stopMining();
            here = this.place(pos, delay);
        } else if (kind == BREAK) {
            here = this.dig(pos, home);
        } else {
            this.stopMining();
            here = this.pour(pos);
        }
        if (!here || this.job == null) this.anchor = null;
        else if (this.anchor == null || mc.player.isInWater() && !this.wetAnchor) this.anchor = this.holdSpot();
        // Works while moving, so a bridge goes up and comes down without stopping for every block.
        boolean arriving = kind == BREAK && !mc.player.isInWater() && this.step == this.path.size() - 1;
        if ((kind == PLACE || arriving) && before.stand.y < mc.player.y + .3) {
            this.anchor = null;
            this.steer(this.heading(before, here));
        } else this.steer(here ? this.anchor : this.waypoint());
    }

    /** Where to walk while placing: on to the spot itself, also when the block can be seen already or was just placed. */
    private Point heading(Job current, boolean here) {
        if (this.job == null) return current.stand;
        return here ? this.path.get(Math.min(this.step, this.path.size() - 1)) : this.waypoint();
    }

    /** Where to stay while working. In water that's close to the middle of the block, or the current takes you along. */
    private Point holdSpot() {
        double x = mc.player.x, z = mc.player.z;
        BlockPos cell = this.standingCell();
        this.wetAnchor = mc.player.isInWater();
        if (this.wetAnchor && cell != null) {
            x = MathHelper.clamp(x, cell.getX() + .3, cell.getX() + .7);
            z = MathHelper.clamp(z, cell.getZ() + .3, cell.getZ() + .7);
        }
        boolean edge = !this.wetAnchor && !solid(new BlockPos(x, mc.player.y - .5, z));
        return new Point(x, mc.player.y, z, edge, false);
    }

    /** Looks the way it has to from the spot it's walking to, instead of at a block that's still ahead or below. */
    private void lookAhead() {
        Job job = this.job;
        if (job.look == null) {
            Vec3d eyes = job.stand.eyes();
            Vec3d point = job.kind == PLACE
                    ? supportPoint(eyes, job.pos, .16)
                    : job.kind == WATER ? pourPoint(eyes, job.pos) : closestPoint(eyes, job.pos);
            if (point == null && job.kind == PLACE) point = supportPoint(eyes, job.pos);
            if (point == null) {
                this.placer.pause(job.pos);
                return;
            }
            job.look = BuilderPlacer.anglesTo(eyes, point);
            if (job.kind != WATER) job.look = this.offStraight(job, eyes);
        }
        this.placer.turn(job.look[0], job.look[1]);
    }

    /** Nobody turns to exactly 90 degrees: a few degrees next to it, if that still hits the right block. */
    private float[] offStraight(Job job, Vec3d eyes) {
        float[] look = job.look;
        if (BuilderPlacer.gridOffset(look[0], 0) > 2) return look;
        float side = MathHelper.wrapDegrees(Math.round(look[0] / 45) * 45F);
        // The same side can be both 180 and -180.
        if (side == -180) side = 180;
        if (side != this.bridgeSide) {
            this.bridgeSide = side;
            this.bridgeOffset = fewDegrees();
        }
        for (int sign = 1; sign >= -1; sign -= 2) {
            float yaw = side + sign * this.bridgeOffset;
            HitResult hit = BuilderPlacer.rayTrace(eyes, yaw, look[1]);
            if (job.kind == PLACE ? BuilderPlacer.isPlacementHit(hit, job.pos) : hits(hit, job.pos)) {
                this.bridgeOffset *= sign;
                return new float[] {yaw, look[1]};
            }
        }
        return look;
    }

    /** 2 to 4 degrees to the left or right. */
    private static float fewDegrees() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        return (2 + random.nextFloat() * 2) * (random.nextBoolean() ? 1 : -1);
    }

    // ---------------------------------------------------------------- the three actions

    private boolean place(BlockPos pos, int delay) {
        if (this.job.stairs) {
            this.lookAhead();
            return false;
        }
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        this.placer.hint = supportPoint(eyes, pos, .16);
        // Only just over the edge the server can see you click the wrong side: move on a little first.
        if (this.placer.hint == null && this.stalled < 6) {
            this.lookAhead();
            return false;
        }
        // Aimed right at the edge of a block, the last bit can be smaller than one step of the mouse: take the middle.
        if (++this.job.tries > 10 && this.placer.hint != null) {
            this.job.look = BuilderPlacer.anglesTo(eyes, this.placer.hint);
            float[] look = this.job.look = this.offStraight(this.job, eyes);
            if (Math.abs(MathHelper.wrapDegrees(look[0] - RotationUtils.serverRotations[0])) > 1
                    || Math.abs(look[1] - RotationUtils.serverRotations[1]) > 1) {
                this.placer.turn(look[0], look[1]);
                return true;
            }
        }
        boolean placed = this.placer.tick(pos, delay, WaterBuilder::blockSlot, 4.0F, null, () -> true);
        if (placed) this.forget();
        else if (this.job.tries > 40) {
            this.fail();
            return false;
        }
        return placed || this.placer.current != null;
    }

    // ---------------------------------------------------------------- stairs

    /**
     * Goes up a staircase backwards with one look: back to the edge, a block against the side, jump, a block under you.
     * False when there's none to go up from here.
     */
    private boolean climb(Set<BlockPos> stairs, int delay) {
        if (this.rise != null && solid(this.rise.top)) this.rise = this.findRise(this.rise.top, stairs);
        if (this.rise != null) {
            double height = mc.player.y - this.rise.from.getY() - 1;
            if (!stairs.contains(this.rise.top) || height < -.3 || height > 2.5 || mc.player.isInWater())
                this.rise = null;
            else if (++this.rise.ticks > 80) {
                this.failedRises.add(this.rise.top);
                this.rise = null;
            }
        }
        if (this.rise == null) {
            BlockPos cell = mc.player.onGround && !mc.player.isInWater() ? this.standingCell() : null;
            if (cell != null) this.rise = this.findRise(cell.add(0, -1, 0), stairs);
            if (this.rise == null) return false;
            this.stopMining();
        }
        if (this.job != null) this.forget();
        this.anchor = this.rest = null;
        this.lost = this.stalled = 0;

        Rise rise = this.rise;
        boolean up = solid(rise.base);
        Direction way = up ? rise.next : direction(rise.from, rise.base);
        BlockPos target = up ? rise.top : rise.base;
        float[] look = this.stairLook(way);
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        float[] sent = RotationUtils.serverRotations;
        boolean aimed = BuilderPlacer.isPlacementHit(BuilderPlacer.rayTrace(eyes, sent[0], sent[1]), target);
        // Only just over the edge the server can see you click the wrong side.
        boolean ready = up
                ? this.airTicks >= rise.wait && mc.player.y >= rise.top.getY() + 1
                : (eyes.x - rise.from.getX() - .5) * way.getOffsetX()
                                + (eyes.z - rise.from.getZ() - .5) * way.getOffsetZ()
                        > .66;
        if (!aimed || !ready) this.placer.turn(look[0], look[1]);
        else if (this.placer.tick(target, delay, WaterBuilder::blockSlot, 4.0F, null, () -> true)) {
            this.sneakTicks = 0;
            if (up) {
                // On to the next one while still in the air.
                this.rise = this.findRise(rise.top, stairs);
                if (this.rise != null) rise = this.rise;
            }
            up = solid(rise.base);
            way = up ? rise.next : direction(rise.from, rise.base);
        }

        BlockPos on = up ? rise.base : rise.from;
        double out = up ? mc.player.onGround ? 0 : .15 : mc.player.onGround ? OVERHANG : .3;
        double x = on.getX() + .5 + out * way.getOffsetX(), z = on.getZ() + .5 + out * way.getOffsetZ();
        this.steer(new Point(x, on.getY() + 1, z, !up && mc.player.onGround, false));
        double past =
                (mc.player.x - on.getX() - .5) * way.getOffsetX() + (mc.player.z - on.getZ() - .5) * way.getOffsetZ();
        // At the edge: keep walking back while sneaking, until the block is there.
        if (!up && mc.player.onGround && past > .5)
            this.keys = this.best(x + .3 * way.getOffsetX(), z + .3 * way.getOffsetZ(), on.getY() + .8, true, 2, 0);
        boolean turned = Math.abs(MathHelper.wrapDegrees(look[0] - sent[0])) < 20 && Math.abs(look[1] - sent[1]) < 10;
        if (up
                && mc.player.onGround
                && turned
                && Math.abs(mc.player.y - on.getY() - 1) < .1
                && Math.abs(x - mc.player.x) < .3
                && Math.abs(z - mc.player.z) < .3) this.keys = this.keys & ~SNEAK | JUMP;
        return true;
    }

    /** Walks to the closest block the staircase goes up from. */
    private boolean planStairs(Set<BlockPos> stairs, Collection<BlockPos> blocks) {
        BlockPos start = this.standingCell();
        if (stairs.isEmpty() || start == null) return false;
        for (Node node : explore(start, null, false)) {
            Rise first = this.findRise(node.feet.add(0, -1, 0), stairs);
            if (first == null) continue;
            BlockPos pos = solid(first.base) ? first.top : first.base;
            Point stand = center(node);
            if (!blocks.contains(pos) || this.hasFailed(pos, stand)) continue;
            this.job = new Job(PLACE, pos, stand);
            this.job.stairs = true;
            this.job.look = this.stairLook(solid(first.base) ? first.next : direction(first.from, first.base));
            this.follow(node, stand);
            return true;
        }
        return false;
    }

    private Rise findRise(BlockPos from, Set<BlockPos> stairs) {
        if (stairs.isEmpty()) return null;
        if (this.goesUp(from, stairs)) return new Rise(from, from, this.nextWay(from, stairs, null));
        for (Direction side : SIDES) {
            BlockPos base = from.offset(side);
            if (this.goesUp(base, stairs) && (solid(base) || stairs.contains(base) && free(base, null)))
                return new Rise(from, base, this.nextWay(base, stairs, side));
        }
        return null;
    }

    private boolean goesUp(BlockPos base, Set<BlockPos> stairs) {
        BlockPos top = base.add(0, 1, 0);
        return stairs.contains(top)
                && !this.failedRises.contains(top)
                && !solid(top)
                && free(top, null)
                && free(top.add(0, 1, 0), null)
                && free(top.add(0, 2, 0), null);
    }

    /** Where it goes from the top of this one, so it's already looking right when it lands. */
    private Direction nextWay(BlockPos base, Set<BlockPos> stairs, Direction way) {
        BlockPos top = base.add(0, 1, 0);
        for (Direction side : SIDES) {
            BlockPos next = top.offset(side);
            if (stairs.contains(next) && !solid(next)) return side;
        }
        if (way != null) return way;
        return this.lookFor != null ? this.lookFor : Direction.NORTH;
    }

    private static Direction direction(BlockPos from, BlockPos to) {
        for (Direction side : SIDES) if (from.offset(side).equals(to)) return side;
        return Direction.NORTH;
    }

    /** Backwards or diagonally backwards, whichever is closest, and down far enough to hit the side and the top. */
    private float[] stairLook(Direction way) {
        if (way == this.lookFor) return this.stairLook;
        this.lookFor = way;
        float back = (float) Math.toDegrees(Math.atan2(-way.getOffsetZ(), -way.getOffsetX())) - 90;
        float current = RotationUtils.serverRotations[0], best = back;
        for (int turn = -45; turn <= 45; turn += 45) {
            if (Math.abs(MathHelper.wrapDegrees(back + turn - current))
                    < Math.abs(MathHelper.wrapDegrees(best - current))) best = back + turn;
        }
        float yaw = best + fewDegrees();
        double slope = (.12 + ThreadLocalRandom.current().nextDouble() * .006) / Math.cos(Math.toRadians(yaw - back));
        return this.stairLook = new float[] {yaw, 90 - (float) Math.toDegrees(Math.atan(slope))};
    }

    /** The softest blocks, they go away quickest later. Sponges are for enemy water. */
    static int blockSlot() {
        return Utils.bestHotbarSlot(
                stack -> BuilderPlacer.isFullBlock(stack) && ((BlockItem) stack.getItem()).getBlock() != Blocks.SPONGE,
                stack -> -((BlockItem) stack.getItem()).getBlock().getMiningTime(mc.world, BlockPos.ORIGIN));
    }

    private boolean dig(BlockPos pos, Predicate<BlockPos> home) {
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        Point now = new Point(mc.player.x, mc.player.y, mc.player.z, false, false);
        // The current can still push you while the block breaks.
        now.half = mc.player.isInWater() ? .18 : .25;
        // Already breaking it: keep the same point, so the aim doesn't wander over the block.
        HitResult hit =
                BuilderPlacer.rayTrace(eyes, RotationUtils.serverRotations[0], RotationUtils.serverRotations[1]);
        boolean aimed = hits(hit, pos);
        Vec3d point = aimed ? hit.facePos : this.plannedPoint(eyes, pos);
        boolean safe = mc.player.onGround && this.staysUp(now, pos);
        if (safe && !pos.equals(this.mining)) {
            // Reachable already, but breaking it from here can cut off the way out.
            BlockPos cell = this.standingCell();
            safe = cell != null && this.wayHome(now, pos, cell, home) < 1.5;
        }
        if (point == null || !safe) {
            this.stopMining();
            this.lookAhead();
            return false;
        }
        this.placer.aim(point);
        if (!pos.equals(this.mining)) this.started = false;
        this.mining = pos;
        int tool = Utils.getTool(mc.world.getBlockState(pos).getBlock());
        if (tool >= 0) mc.player.inventory.selectedSlot = tool;
        return true;
    }

    /** Where it's already turning to, when that hits the block from here too. */
    private Vec3d plannedPoint(Vec3d eyes, BlockPos pos) {
        float[] look = this.job.look;
        HitResult hit = look == null ? null : BuilderPlacer.rayTrace(eyes, look[0], look[1]);
        return hits(hit, pos) ? hit.facePos : closestPoint(eyes, pos);
    }

    /** Runs where Minecraft handles the attack button. True: the button shouldn't do anything itself. */
    boolean handleMining() {
        if (this.mining == null || !Utils.nullCheck()) return false;
        // The server only knows the rotation that was sent last, so that one has to be on the block.
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        HitResult hit =
                BuilderPlacer.rayTrace(eyes, RotationUtils.serverRotations[0], RotationUtils.serverRotations[1]);
        // Breaking goes by how fast you were when you started, so start again when your head gets out of the water.
        boolean wet = nearWater(eyes) || this.dryTicks < 2;
        if (!solid(this.mining) || !hits(hit, this.mining) || this.started && this.minedWet && !wet) {
            mc.interactionManager.stopMiningBlock();
            this.started = false;
            return true;
        }
        // Dry for you but maybe not for the server: break as slowly as under water, or it puts the block back.
        boolean cooling = ((IAccessorPlayerControllerMP) mc.interactionManager).getBlockHitDelay() > 0;
        if (this.started && !cooling && wet && !underWater(eyes) && ++this.slowTicks % 5 != 0) {
            mc.player.swingArm();
            return true;
        }
        if (!this.started) this.minedWet = wet;
        this.started = true;
        if (mc.interactionManager.tickBlockMining(this.mining, hit.face)) {
            mc.particleManager.addBlockMiningParticles(this.mining, hit.face);
            mc.player.swingArm();
        }
        // The look that's sent after the last hit counts for it too, so don't turn to the next block yet.
        if (!solid(this.mining)) this.placer.keepAim();
        return true;
    }

    private void stopMining() {
        if (this.mining != null && mc.interactionManager != null) mc.interactionManager.stopMiningBlock();
        this.mining = null;
        this.started = false;
    }

    /** Which side of the source it's poured against: the floor, or a wall when there's none. */
    private static Direction pourSide(Vec3d eyes, BlockPos source) {
        if (solid(source.offset(Direction.DOWN))) return Direction.DOWN;
        for (Direction side : Direction.values())
            if (solid(source.offset(side)) && facePoint(eyes, source.offset(side), side.getOpposite()) != null)
                return side;
        return Direction.DOWN;
    }

    private static Vec3d pourPoint(Vec3d eyes, BlockPos source) {
        Direction side = pourSide(eyes, source);
        return facePoint(eyes, source.offset(side), side.getOpposite());
    }

    /** Looking almost flat over the blocks, the water easily ends up one short. */
    private static boolean tooFlat(Vec3d eyes, BlockPos source) {
        double away = Math.hypot(eyes.x - source.getX() - .5, eyes.z - source.getZ() - .5);
        return away > 2 * (eyes.y - source.getY());
    }

    /** Empties the bucket on top of the block under {@code source}, or against the one next to it. */
    private boolean pour(BlockPos source) {
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        // Halfway a jump it may look fine, but you still have to land.
        boolean jumping = !mc.player.onGround && !mc.player.isInWater();
        if (jumping || tooFlat(eyes, source) && !tooFlat(this.job.stand.eyes(), source)) {
            this.steadyTicks = 0;
            this.lookAhead();
            return false;
        }
        Direction side = pourSide(eyes, source), face = side.getOpposite();
        BlockPos floor = source.offset(side);
        HitResult hit =
                BuilderPlacer.rayTrace(eyes, RotationUtils.serverRotations[0], RotationUtils.serverRotations[1]);
        boolean aimed = BuilderPlacer.hitsFace(hit, floor, face)
                && (face != Direction.UP
                        || Math.abs(hit.facePos.x - floor.getX() - .5) < .3
                                && Math.abs(hit.facePos.z - floor.getZ() - .5) < .3);
        // The server looks along its own line. Sneaking eyes are lower on newer servers, then that can hit the side.
        // So only sneaking when there's no other way, after a second.
        this.steadyTicks = aimed ? this.steadyTicks + (mc.player.isSneaking() ? 1 : 10) : 0;
        Vec3d point = aimed ? hit.facePos : facePoint(eyes, floor, face);
        int slot = Utils.findHotbarSlot(stack -> stack != null && stack.getItem() == Items.WATER_BUCKET);
        if (point == null || slot < 0) {
            this.placer.aim(floor);
            return false;
        }
        this.placer.aim(point);
        mc.player.inventory.selectedSlot = slot;
        // A bucket uses the rotation the server already has, unlike a block.
        if (this.steadyTicks < 20 || this.waterCooldown > 0 || !mc.player.onGround) return true;
        this.waterCooldown = 12;
        ItemStack held = mc.player.inventory.getItem(slot);
        RotationHelper helper = RotationHelper.get();
        helper.beginSwap(mc.player, RotationUtils.serverRotations[0], RotationUtils.serverRotations[1], true);
        try {
            if (!mc.interactionManager.useBlock(mc.player, mc.world, held, floor, face, hit.facePos)
                    && mc.interactionManager.useItem(mc.player, mc.world, held)) mc.player.swingArm();
        } finally {
            helper.endSwap(mc.player);
        }
        return true;
    }

    // ---------------------------------------------------------------- what to do next, and from where

    private void plan(int kind, Collection<BlockPos> blocks, Predicate<BlockPos> home) {
        BlockPos start = this.standingCell();
        if (start == null) return;
        List<Node> nodes = explore(start, null, false);
        List<BlockPos> order = new ArrayList<>(blocks);
        if (kind == BREAK) {
            // The dead end first, working back to the way out.
            Map<BlockPos, Double> fromHome = distances(home, start);
            order.sort(Comparator.comparingDouble(pos -> -nearestDistance(pos, fromHome)));
            for (BlockPos pos : order) if (this.findStand(kind, Collections.singletonList(pos), nodes, home)) return;
            // Nothing left to do from here and the way out is cut off: only then try the jump through the water.
            if (distanceHome(start, null, home) < RISK_COST) return;
            nodes = explore(start, null, true);
            for (BlockPos pos : order) if (this.findStand(kind, Collections.singletonList(pos), nodes, home)) return;
        } else {
            order.sort(Comparator.comparingDouble(
                    pos -> pos.squaredDistanceToCenter(mc.player.x, mc.player.y - .5, mc.player.z)));
            this.findStand(kind, order, nodes, home);
        }
    }

    private boolean findStand(int kind, List<BlockPos> order, List<Node> nodes, Predicate<BlockPos> home) {
        double bestCost = Double.MAX_VALUE;
        Node bestNode = null;
        Job best = null;
        for (Node node : nodes) {
            if (node.cost >= bestCost) break;
            for (Point point : points(node.feet)) {
                double cost = node.cost
                        + (point.edge ? kind == BREAK ? 2.5 : .6 : 0)
                        + .5 * Math.hypot(point.x - node.feet.getX() - .5, point.z - node.feet.getZ() - .5);
                if (cost >= bestCost) continue;
                for (BlockPos pos : order) {
                    if (this.hasFailed(pos, point)) continue;
                    double extra = this.usable(kind, pos, point, node, home);
                    if (cost + extra >= bestCost) continue;
                    bestCost = cost + extra;
                    bestNode = node;
                    best = new Job(kind, pos, point);
                    break;
                }
            }
        }
        if (best == null) return false;
        this.job = best;
        this.follow(bestNode, best.stand);
        return true;
    }

    private void follow(Node end, Point stand) {
        List<Point> route = new ArrayList<>();
        route.add(stand);
        // The last cell itself is replaced by the exact spot in it, except after a jump: land in the middle first.
        if (end.jump) route.add(center(end));
        for (Node node = end.previous; node != null && node.previous != null; node = node.previous)
            route.add(center(node));
        Collections.reverse(route);
        this.path = route;
        this.startStep(0);
    }

    private boolean hasFailed(BlockPos pos, Point point) {
        for (Job other : this.failed) {
            if (other.pos.equals(pos)
                    && Math.abs(other.stand.x - point.x) < .01
                    && Math.abs(other.stand.y - point.y) < .01
                    && Math.abs(other.stand.z - point.z) < .01) return true;
        }
        return false;
    }

    private static Point center(Node node) {
        return new Point(node.feet.getX() + .5, node.feet.getY(), node.feet.getZ() + .5, false, node.jump);
    }

    /** Extra cost of doing it from here, or a huge number when that isn't possible. */
    private double usable(int kind, BlockPos pos, Point point, Node node, Predicate<BlockPos> home) {
        Vec3d eyes = point.eyes();
        if (pos.squaredDistanceToCenter(eyes.x, eyes.y, eyes.z) > 36) return Double.MAX_VALUE;
        if (kind == PLACE) {
            if (point.box().intersects(BuilderPlacer.blockBox(pos)) || supportPoint(eyes, pos) == null)
                return Double.MAX_VALUE;
            return 0;
        }
        if (kind == WATER) {
            double away = Math.hypot(point.x - pos.getX() - .5, point.z - pos.getZ() - .5);
            if (away < .95 || pourPoint(eyes, pos) == null) return Double.MAX_VALUE;
            return (point.edge ? 5 : 0) + (tooFlat(eyes, pos) ? 10 : 0);
        }
        if (!this.staysUp(point, pos) || visiblePoint(eyes, pos) == null) return Double.MAX_VALUE;
        double extra = this.wayHome(point, pos, node.feet, home);
        return supported(point, pos) ? extra : extra + DROP_COST;
    }

    /** After this block is gone there still has to be a way home: how much longer it gets, huge when there's none. */
    private double wayHome(Point point, BlockPos pos, BlockPos cell, Predicate<BlockPos> home) {
        double before = distanceHome(cell, null, home);
        if (before == Double.MAX_VALUE) return 0;
        BlockPos feet = supported(point, pos) ? cell : cell.add(0, -1, 0);
        if (supported(point, pos) && cell.add(0, -1, 0).equals(pos)) {
            feet = null;
            for (Direction side : SIDES) {
                BlockPos next = cell.offset(side);
                if (standable(next, pos) && overlaps(point, next.add(0, -1, 0))) feet = next;
            }
            if (feet == null) return Double.MAX_VALUE;
        }
        double after = distanceHome(feet, pos, home);
        return after == Double.MAX_VALUE ? after : Math.max(0, after - before);
    }

    private static double distanceHome(BlockPos from, BlockPos without, Predicate<BlockPos> home) {
        for (boolean risky : new boolean[] {false, true}) {
            for (Node node : explore(from, without, risky))
                if (home.test(node.feet.add(0, -1, 0))) return node.cost + (risky ? RISK_COST : 0);
        }
        return Double.MAX_VALUE;
    }

    private static boolean underWater(Vec3d eyes) {
        return isWater(new BlockPos(eyes.x, eyes.y, eyes.z));
    }

    /** Same, with room for the small steps (up to .03) that aren't sent to the server. */
    private static boolean nearWater(Vec3d eyes) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) if (underWater(eyes.add(dx * .04, 0, dz * .04))) return true;
        return false;
    }

    private static boolean isWater(BlockPos pos) {
        return mc.world.getBlockState(pos).getBlock().getMaterial() == Material.WATER;
    }

    /** Breaking {@code pos} doesn't make you fall further than one block. */
    private boolean staysUp(Point point, BlockPos pos) {
        return supported(point, pos) || above(point, pos) && pos.getY() == floorY(point) && solid(pos.add(0, -1, 0));
    }

    /** The middle of the player is well inside the block: you drop straight down, also in a current. */
    private static boolean above(Point point, BlockPos pos) {
        return Math.abs(point.x - pos.getX() - .5) < .3 && Math.abs(point.z - pos.getZ() - .5) < .3;
    }

    private static boolean supported(Point point, BlockPos without) {
        int y = floorY(point);
        for (int x = (int) Math.floor(point.x - point.half); x <= (int) Math.floor(point.x + point.half); x++) {
            for (int z = (int) Math.floor(point.z - point.half); z <= (int) Math.floor(point.z + point.half); z++) {
                BlockPos floor = new BlockPos(x, y, z);
                if (!floor.equals(without) && solid(floor)) return true;
            }
        }
        return false;
    }

    private static boolean overlaps(Point point, BlockPos floor) {
        return floor.getY() == floorY(point)
                && point.x + point.half > floor.getX()
                && point.x - point.half < floor.getX() + 1
                && point.z + point.half > floor.getZ()
                && point.z - point.half < floor.getZ() + 1;
    }

    private static int floorY(Point point) {
        return (int) Math.floor(point.y - .01);
    }

    /** Walking distance from the way out, measured over everything that still stands. */
    private static Map<BlockPos, Double> distances(Predicate<BlockPos> home, BlockPos start) {
        Map<BlockPos, Double> result = new HashMap<>();
        Node exit = null;
        for (Node node : explore(start, null, true)) {
            if (home.test(node.feet.add(0, -1, 0))) {
                exit = node;
                break;
            }
            // No way out: end at the bottom, you can't climb back up against the water.
            if (node.feet.getY() < (exit == null ? start : exit.feet).getY()) exit = node;
        }
        if (exit == null) return result;
        for (Node node : explore(exit.feet, null, true)) result.put(node.feet.add(0, -1, 0), node.cost);
        return result;
    }

    private static double nearestDistance(BlockPos pos, Map<BlockPos, Double> distances) {
        Double distance = distances.get(pos);
        if (distance != null) return distance;
        // Nothing to stand on there (a block under another one): as far as the closest one next to it.
        double best = 0;
        for (Map.Entry<BlockPos, Double> entry : distances.entrySet()) {
            BlockPos other = entry.getKey();
            if (Math.abs(other.getX() - pos.getX()) + Math.abs(other.getZ() - pos.getZ()) <= 1
                    && Math.abs(other.getY() - pos.getY()) <= 2) best = Math.max(best, entry.getValue() - .5);
        }
        return best;
    }

    // ---------------------------------------------------------------- standing and walking

    private BlockPos standingCell() {
        int y = (int) Math.floor(mc.player.y + .3);
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int x = (int) Math.floor(mc.player.x - .3); x <= (int) Math.floor(mc.player.x + .3); x++) {
            for (int z = (int) Math.floor(mc.player.z - .3); z <= (int) Math.floor(mc.player.z + .3); z++) {
                BlockPos feet = new BlockPos(x, y, z);
                double distance = Math.hypot(x + .5 - mc.player.x, z + .5 - mc.player.z);
                if (distance < bestDistance && standable(feet, null)) {
                    bestDistance = distance;
                    best = feet;
                }
            }
        }
        return best;
    }

    /** Every cell you can walk or jump to, closest first. {@code without} counts as already broken, {@code risky} also
     * jumps against the current. */
    private static List<Node> explore(BlockPos start, BlockPos without, boolean risky) {
        List<Node> result = new ArrayList<>();
        Set<BlockPos> done = new HashSet<>();
        PriorityQueue<Node> queue = new PriorityQueue<>(Comparator.comparingDouble(node -> node.cost));
        queue.add(new Node(start, null, 0, false));
        while (!queue.isEmpty() && result.size() < 400) {
            Node node = queue.remove();
            if (!done.add(node.feet)) continue;
            result.add(node);
            for (Direction side : SIDES) {
                BlockPos next = node.feet.offset(side);
                if (Math.abs(next.getX() - start.getX()) > RANGE || Math.abs(next.getZ() - start.getZ()) > RANGE)
                    continue;
                if (standable(next, without)) {
                    add(queue, done, next, node, 1, false);
                } else if (standable(next.add(0, 1, 0), without) && free(node.feet.add(0, 2, 0), without)) {
                    add(queue, done, next.add(0, 1, 0), node, 2, true);
                } else if (free(next, without) && free(next.add(0, 1, 0), without)) {
                    if (standable(next.add(0, -1, 0), without)) {
                        add(queue, done, next.add(0, -1, 0), node, 1.5, false);
                        continue;
                    }
                    BlockPos far = next.offset(side);
                    // From water you can't jump against the current.
                    if (!risky && isWater(node.feet) && (isWater(far) || isWater(far.add(0, -1, 0)))) continue;
                    if (!free(next.add(0, 2, 0), without) || !free(node.feet.add(0, 2, 0), without)) continue;
                    // The current grabs you in mid-air, so only jump through water when there's no other way.
                    double gap = isWater(next) ? WET_GAP_COST : GAP_COST;
                    if (standable(far, without)) add(queue, done, far, node, gap, true);
                    else if (free(far, without) && standable(far.add(0, -1, 0), without))
                        add(queue, done, far.add(0, -1, 0), node, gap, true);
                }
            }
        }
        return result;
    }

    private static void add(
            PriorityQueue<Node> queue, Set<BlockPos> done, BlockPos feet, Node from, double cost, boolean jump) {
        if (!done.contains(feet)) queue.add(new Node(feet, from, from.cost + cost, jump));
    }

    /** The middle of a cell, spots towards its sides, and hanging over the sides that have nothing next to them. */
    private static List<Point> points(BlockPos feet) {
        List<Point> result = new ArrayList<>(13);
        double x = feet.getX() + .5, y = feet.getY(), z = feet.getZ() + .5;
        result.add(new Point(x, y, z, false, false));
        for (Direction side : SIDES) {
            result.add(new Point(x + .25 * side.getOffsetX(), y, z + .25 * side.getOffsetZ(), false, false));
            BlockPos next = feet.offset(side);
            if (solid(next.add(0, -1, 0)) || !free(next, null) || !free(next.add(0, 1, 0), null)) continue;
            // The current pushes you on and sneaking is too weak to come back, so stay well on the block.
            if (isWater(feet)) continue;
            result.add(new Point(x + OVERHANG * side.getOffsetX(), y, z + OVERHANG * side.getOffsetZ(), true, false));
        }
        return result;
    }

    private static boolean standable(BlockPos feet, BlockPos without) {
        BlockPos floor = feet.add(0, -1, 0);
        if (floor.equals(without) || !solid(floor)) return false;
        if (mc.world.getBlockState(floor).getBlock() instanceof BedBlock) return false;
        return free(feet, without) && free(feet.add(0, 1, 0), without);
    }

    private static boolean free(BlockPos pos, BlockPos without) {
        if (pos.equals(without)) return true;
        BlockState state = mc.world.getBlockState(pos);
        return state.getBlock().getCollisionShape(mc.world, pos, state) == null;
    }

    private static boolean solid(BlockPos pos) {
        return WaterHelper.solid(pos);
    }

    // ---------------------------------------------------------------- what's visible

    private static boolean hits(HitResult hit, BlockPos pos) {
        return hit != null && hit.type == HitResult.Type.BLOCK && hit.getPos().equals(pos);
    }

    private static Vec3d visiblePoint(Vec3d eyes, BlockPos pos) {
        for (Direction face : Direction.values()) {
            Vec3d point = facePoint(eyes, pos, face);
            if (point != null) return point;
        }
        return null;
    }

    /** On the side that takes the least turning. */
    private static Vec3d closestPoint(Vec3d eyes, BlockPos pos) {
        Vec3d best = null;
        double bestTurn = Double.MAX_VALUE;
        for (Direction face : Direction.values()) {
            Vec3d point = facePoint(eyes, pos, face);
            if (point == null) continue;
            float[] look = BuilderPlacer.anglesTo(eyes, point);
            double turn = Math.hypot(
                    MathHelper.wrapDegrees(look[0] - RotationUtils.serverRotations[0]),
                    look[1] - RotationUtils.serverRotations[1]);
            if (turn >= bestTurn) continue;
            bestTurn = turn;
            best = point;
        }
        return best;
    }

    /** A spot on a neighbour that places a block at {@code pos}. */
    private static Vec3d supportPoint(Vec3d eyes, BlockPos pos) {
        return supportPoint(eyes, pos, .05);
    }

    private static Vec3d supportPoint(Vec3d eyes, BlockPos pos, double margin) {
        for (Direction side : Direction.values()) {
            BlockPos support = pos.offset(side);
            if (!solid(support)) continue;
            Vec3d point = facePoint(eyes, support, side.getOpposite(), margin);
            if (point != null) return point;
        }
        return null;
    }

    private static Vec3d facePoint(Vec3d eyes, BlockPos pos, Direction face) {
        return facePoint(eyes, pos, face, .05);
    }

    private static Vec3d facePoint(Vec3d eyes, BlockPos pos, Direction face, double margin) {
        int nx = face.getOffsetX(), ny = face.getOffsetY(), nz = face.getOffsetZ();
        double cx = pos.getX() + .5 + nx * .5, cy = pos.getY() + .5 + ny * .5, cz = pos.getZ() + .5 + nz * .5;
        // Behind the face, or so flat against it that a small error misses it.
        if ((eyes.x - cx) * nx + (eyes.y - cy) * ny + (eyes.z - cz) * nz < margin) return null;
        double reach = mc.interactionManager.getReach() - .1;
        for (double a : SAMPLES) {
            for (double b : SAMPLES) {
                double x = nx != 0 ? cx : pos.getX() + a;
                double y = ny != 0 ? cy : pos.getY() + (nx != 0 ? a : b);
                double z = nz != 0 ? cz : pos.getZ() + b;
                double dx = x - eyes.x, dy = y - eyes.y, dz = z - eyes.z;
                if (dx * dx + dy * dy + dz * dz > reach * reach) continue;
                HitResult hit = mc.world.rayTrace(
                        eyes, new Vec3d(x - nx * .01, y - ny * .01, z - nz * .01), false, false, true);
                if (BuilderPlacer.hitsFace(hit, pos, face)) return new Vec3d(x, y, z);
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- keys

    private Point waypoint() {
        while (this.step < this.path.size()) {
            Point next = this.path.get(this.step);
            boolean last = this.step == this.path.size() - 1;
            double distance = Math.hypot(next.x - mc.player.x, next.z - mc.player.z);
            boolean there = Math.abs(next.y - mc.player.y) < .3 && distance < (!last ? .3 : next.edge ? .06 : .15);
            if (!there) {
                if (distance < this.closest - .02) {
                    this.closest = distance;
                    this.stalled = 0;
                } else if (++this.stalled > 25) {
                    // Pushed away or something changed: look at it again from here.
                    this.fail();
                    return null;
                }
                return next;
            }
            if (last) {
                // There, but the block still can't be seen from the real position.
                if (++this.stalled > 8) this.fail();
                return next;
            }
            this.startStep(this.step + 1);
        }
        return null;
    }

    /** The keys that point at a cell, also when you're pressed against it (that's how you climb out of water). */
    private static int towards(BlockPos cell) {
        double angle = Math.toDegrees(Math.atan2(cell.getZ() + .5 - mc.player.z, cell.getX() + .5 - mc.player.x)) - 90;
        int turns = Math.round(MathHelper.wrapDegrees((float) angle - mc.player.yaw) / 45) & 7;
        return AROUND[turns];
    }

    private static BlockPos rescueCell() {
        BlockPos here = new BlockPos(mc.player);
        BlockPos best = null;
        double bestCost = Double.MAX_VALUE;
        int top = mc.player.isInWater() ? 6 : 0;
        for (int dx = -3; dx <= 3; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                for (int dy = -4; dy <= top; dy++) {
                    BlockPos cell = here.add(dx, dy, dz);
                    double cost = Math.hypot(cell.getX() + .5 - mc.player.x, cell.getZ() + .5 - mc.player.z)
                            + .7 * Math.max(0, cell.getY() - mc.player.y);
                    if (cost >= bestCost || !standable(cell, null)) continue;
                    bestCost = cost;
                    best = cell;
                }
            }
        }
        return best;
    }

    private static boolean floorBelow() {
        for (double y = mc.player.y - .05; y > mc.player.y - 1.5; y--) {
            Point point = new Point(mc.player.x, y, mc.player.z, false, false);
            if (supported(point, null)) return true;
        }
        return false;
    }

    private void startStep(int index) {
        this.step = index;
        this.stalled = 0;
        this.closest = Double.MAX_VALUE;
        this.jumping = false;
    }

    /** Picks the keys that get closest to the target without falling. No target: just stay on the block. */
    private void steer(Point target) {
        if (mc.player.onGround) {
            BlockPos cell = this.standingCell();
            if (cell != null) this.lastSafe = cell;
        }
        if (this.lastSafe != null && !mc.player.onGround && mc.player.y < this.lastSafe.getY() - .3 && !floorBelow()) {
            // Fell: to the closest block that's still there. In falling water you can swim back up for it.
            this.forget();
            BlockPos cell = rescueCell();
            if (cell == null) return;
            boolean level = mc.player.y > cell.getY() - .6;
            this.keys = level ? towards(cell) : 0;
            if (mc.player.isInWater() && mc.player.y < cell.getY() + .1) this.keys |= JUMP;
            return;
        }
        double x = target == null ? mc.player.x : target.x, z = target == null ? mc.player.z : target.z;
        double floor = Math.min(mc.player.y, target == null ? mc.player.y : target.y) - .2;
        if (mc.player.onGround && target != null && !target.jump && target.y < mc.player.y - .5) {
            // One down: walk on past the edge, the middle of the next block can be right under your heels.
            double distance = Math.hypot(x - mc.player.x, z - mc.player.z);
            if (distance > .02 && distance < .6) {
                x += (x - mc.player.x) / distance * .3;
                z += (z - mc.player.z) / distance * .3;
            }
        }
        if (!mc.player.onGround && this.jumping && target != null && mc.player.isInWater()) {
            int leap = this.leap(target);
            if (leap != 0) this.leapKeys = leap;
            this.keys = this.leapKeys;
            return;
        }
        if (!mc.player.onGround && !mc.player.isInWater()) {
            this.keys = this.best(x, z, -1, false, 3, .3);
            return;
        }
        if (target != null && target.jump && target.y > mc.player.y - 1.2) {
            boolean up = target.y > mc.player.y + .5;
            double distance = Math.hypot(x - mc.player.x, z - mc.player.z);
            if (up || distance > 1.1) {
                int leap = this.leap(target);
                if (leap != 0) {
                    this.jumping = true;
                    this.keys = this.leapKeys = leap;
                    return;
                }
            }
        }
        double away = Math.hypot(x - mc.player.x, z - mc.player.z);
        // At an edge: hold it until the block is there. Anywhere else walking is precise enough.
        boolean edge = target != null && target.edge && away < 1;
        // In water it's better to walk back to the middle than to sneak at the side.
        boolean held = this.sneakTicks > 0
                && (edge || !mc.player.isInWater())
                && this.stalled <= 6
                && (edge || away < 1.2 || this.sneakTicks > HOLD_SNEAK);
        if (held && edge) this.sneakTicks = Math.max(this.sneakTicks, 2);
        // Close enough: don't correct every little push, as long as it's safe to just stand there.
        // On top of the block it's breaking: near its side the current pushes you off and it has to start again.
        boolean onIt = this.wetAnchor
                && target != null
                && target == this.anchor
                && this.job != null
                && above(new Point(x, target.y, z, false, false), this.job.pos)
                && this.job.pos.getY() < target.y;
        if (!held && !edge && away < (onIt ? .06 : .2) && this.staysWithout(floor)) {
            this.keys = 0;
            return;
        }
        int chosen = this.best(x, z, floor, held, 2, edge ? .04 : 2);
        if (chosen == SNEAK && mc.player.isInWater() && this.lastSafe != null && this.stalled > 6) {
            // Pushed against the edge, where sneaking is too weak to get back: swim.
            int leap = this.leap(center(new Node(this.lastSafe, null, 0, false)));
            if (leap != 0) {
                this.jumping = true;
                this.keys = this.leapKeys = leap;
                return;
            }
        }
        if ((chosen & SNEAK) != 0 && this.sneakTicks == 0) {
            this.sneakTicks = ThreadLocalRandom.current().nextInt(2, 4);
            // It stays dangerous for a while when blocks around you disappear.
            if (this.job != null && this.job.kind == BREAK) this.sneakTicks += HOLD_SNEAK;
        }
        this.keys = chosen;
    }

    /** Standing still without sneaking doesn't end in falling off. */
    private boolean staysWithout(double floor) {
        SimulatedPlayer sim = simulate(0, false);
        for (int i = 0; i < (mc.player.isInWater() ? 9 : 5); i++) sim.tick();
        return sim.box.minY >= floor;
    }

    private int best(double x, double z, double floor, boolean sneaking, int held, double sneakCost) {
        int best = SNEAK;
        boolean swimming = mc.player.isInWater();
        double bestScore = Double.MAX_VALUE;
        for (int sneak = sneaking ? 1 : 0; sneak < 2; sneak++) {
            for (int direction : DIRECTIONS) {
                SimulatedPlayer sim = simulate(direction, sneak == 1);

                for (int i = 0; i < held; i++) sim.tick();
                // Against the current you keep swimming.
                if (!swimming) release(sim);
                for (int i = 0; i < (swimming ? 7 : 3); i++) sim.tick();
                if (floor >= 0 && sim.box.minY < floor) continue;
                double px = (sim.box.minX + sim.box.maxX) / 2, pz = (sim.box.minZ + sim.box.maxZ) / 2;
                double score = Math.hypot(px - x, pz - z) + sneak * sneakCost + (direction == 0 ? 0 : .01);
                if (score < bestScore) {
                    bestScore = score;
                    best = direction | (sneak == 1 ? SNEAK : 0);
                }
            }
            // Walking normally gets there just fine.
            if (sneak == 0 && bestScore < .05) break;
        }
        return best;
    }

    /** Direction + jump that really lands on the target, or 0. */
    private int leap(Point target) {
        boolean swimming = mc.player.isInWater();
        int best = 0;
        // Climbing out of water you come down on the side of the block, not in the middle.
        double bestDistance = swimming && target.y > mc.player.y + .5 ? .95 : .65;
        for (int direction : DIRECTIONS) {
            if (direction == 0) continue;
            SimulatedPlayer sim = simulate(direction | JUMP, false);
            for (int i = 0; i < (swimming ? 40 : 16); i++) {
                sim.tick();
                if (!swimming) sim.movementInput.jumping = false;
                if (i > 3 && sim.onGround && Math.abs(sim.box.minY - target.y) < .1) {
                    double distance = Math.hypot(
                            (sim.box.minX + sim.box.maxX) / 2 - target.x, (sim.box.minZ + sim.box.maxZ) / 2 - target.z);
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = direction | JUMP;
                    }
                    break;
                }
            }
        }
        return best;
    }

    private static SimulatedPlayer simulate(int keys, boolean sneak) {
        Input input = new Input();
        float axis = sneak ? .3F : 1F;
        input.sneaking = sneak;
        input.jumping = (keys & JUMP) != 0;
        input.movementForward = axis * (Integer.bitCount(keys & FORWARD) - Integer.bitCount(keys & BACK));
        input.movementSideways = axis * (Integer.bitCount(keys & LEFT) - Integer.bitCount(keys & RIGHT));
        RotationHelper rotations = RotationHelper.get();
        Float yaw = rotations.fixMovement() ? rotations.getServerYaw() : null;
        if (yaw != null && !rotations.ownsServerRelativeMovement())
            RotationHelper.remapMovement(input, mc.player.yaw, yaw);
        SimulatedPlayer sim = SimulatedPlayer.fromClientPlayer(input);
        if (yaw != null) sim.rotationYaw = yaw;
        return sim;
    }

    private static void release(SimulatedPlayer sim) {
        sim.movementInput.movementForward = 0;
        sim.movementInput.movementSideways = 0;
        sim.movementInput.jumping = false;
    }

    int keys() {
        return this.keys;
    }
}
