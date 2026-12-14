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
    private static final int FORWARD = 1, BACK = 2, LEFT = 4, RIGHT = 8, JUMP = 16, SNEAK = 64;
    private static final int[] DIRECTIONS = {
        0, FORWARD, BACK, LEFT, RIGHT, FORWARD | LEFT, FORWARD | RIGHT, BACK | LEFT, BACK | RIGHT
    };
    /** Clockwise from straight ahead. */
    private static final int[] AROUND = {
        FORWARD, FORWARD | RIGHT, RIGHT, BACK | RIGHT, BACK, BACK | LEFT, LEFT, FORWARD | LEFT
    };

    private static final Direction[] SIDES = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
    private static final int RANGE = 26;
    /** As far as the middle of the player can hang over an edge while sneaking. */
    private static final double OVERHANG = .72;

    private static final double[] SAMPLES = {.5, .15, .85};
    private static final double GAP_COST = 5, WET_GAP_COST = 14, DROP_COST = 8, RISK_COST = 40;

    private final BuilderPlacer placer = new BuilderPlacer(true);
    private Job job;
    private List<Point> path = Collections.emptyList();
    private BlockPos lastSafe;
    private int steadyTicks;
    private Point anchor;
    private boolean wetAnchor;
    private int leapKeys, failures;
    /** Spots that didn't work out since the last block that did. */
    private final List<Job> failed = new ArrayList<>();

    private int step, stalled, keys, sneakTicks, waterCooldown, lost, airTicks;
    private double closest;
    private BlockPos mining;
    private Direction miningFace;
    private int savedSlot = -1;
    private boolean jumping;

    /** What has to happen: one block and from where. */
    private static final class Job {
        final int kind;
        final BlockPos pos;
        final Point stand;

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
        this.placer.reset();
        if (mc.player != null) {
            mc.player.inventory.selectedSlot = this.savedSlot;
            this.placer.returnToView();
        }
        this.savedSlot = -1;
        this.failed.clear();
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

    /** You took over for a moment: let go of everything, continue from where you are afterwards. */
    void pause() {
        this.stopMining();
        this.forget();
        this.placer.pause(null);
        this.lost = this.failures = 0;
        this.failed.clear();
    }

    /**
     * @param blocks what to do now
     * @param home blocks to stay connected to while breaking, so it never cuts off its own way back
     */
    void tick(int kind, Collection<BlockPos> blocks, Predicate<BlockPos> home, int delay, boolean steer) {
        if (this.savedSlot == -1) this.savedSlot = mc.player.inventory.selectedSlot;
        this.keys = 0;
        if (this.waterCooldown > 0) this.waterCooldown--;
        if (this.sneakTicks > 0) this.sneakTicks--;
        this.airTicks = mc.player.onGround ? 0 : this.airTicks + 1;
        if (this.job != null && (this.job.kind != kind || !blocks.contains(this.job.pos))) {
            this.forget();
            this.failed.clear();
            this.failures = 0;
        }

        if (this.job == null && (mc.player.onGround || mc.player.isInWater())) this.plan(kind, blocks, home);
        if (this.job == null) {
            this.stopMining();
            if (!blocks.isEmpty()) this.lost++;
            BlockPos look = blocks.isEmpty() ? null : blocks.iterator().next();
            this.placer.pause(look);
            this.steer(null, steer);
            return;
        }
        this.lost = 0;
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
        this.steer(here ? this.anchor : this.waypoint(), steer);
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
        return new Point(x, mc.player.y, z, false, false);
    }

    // ---------------------------------------------------------------- the three actions

    private boolean place(BlockPos pos, int delay) {
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        this.placer.hint = supportPoint(eyes, pos, .16);
        // Only just over the edge the server can see you click the wrong side: move on a little first.
        if (this.placer.hint == null && this.stalled < 6) {
            this.placer.pause(pos);
            return false;
        }
        boolean placed = this.placer.tick(pos, delay, WaterBuilder::blockSlot, 4.0F, null, () -> true);
        if (placed) this.forget();
        return placed || this.placer.current != null;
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
        Vec3d point = aimed ? hit.facePos : visiblePoint(eyes, pos);
        boolean safe = mc.player.onGround && this.staysUp(now, pos);
        if (safe && !pos.equals(this.mining)) {
            // Reachable already, but breaking it from here can cut off the way out.
            BlockPos cell = this.standingCell();
            safe = cell != null && this.wayHome(now, pos, cell, home) < 1.5;
            // Worth walking on when that's out of the water.
            Point stand = this.job.stand;
            if (underWater(eyes)
                    && !underWater(stand.eyes())
                    && Math.hypot(stand.x - now.x, stand.z - now.z) > .3
                    && this.stalled < 12) safe = false;
        }
        if (point == null || !safe) {
            this.stopMining();
            this.placer.aim(pos);
            return false;
        }
        this.placer.aim(point);
        this.mining = pos;
        this.miningFace = aimed ? hit.face : null;
        int tool = Utils.getTool(mc.world.getBlockState(pos).getBlock());
        if (tool >= 0) mc.player.inventory.selectedSlot = tool;
        return true;
    }

    /** Runs where Minecraft handles the attack button. True: the button shouldn't do anything itself. */
    boolean handleMining() {
        if (this.mining == null || !Utils.nullCheck()) return false;
        // The server only knows the rotation that was sent last, so that one has to be on the block.
        HitResult hit = BuilderPlacer.rayTrace(
                mc.player.getEyePosition(1.0F), RotationUtils.serverRotations[0], RotationUtils.serverRotations[1]);
        if (!solid(this.mining) || !hits(hit, this.mining)) {
            mc.interactionManager.stopMiningBlock();
            return true;
        }
        if (this.miningFace == null) this.miningFace = hit.face;
        if (mc.interactionManager.tickBlockMining(this.mining, hit.face)) {
            mc.particleManager.addBlockMiningParticles(this.mining, hit.face);
            mc.player.swingArm();
        }
        return true;
    }

    private void stopMining() {
        if (this.mining != null && mc.interactionManager != null) mc.interactionManager.stopMiningBlock();
        this.mining = null;
        this.miningFace = null;
    }

    /** Empties the bucket on top of the block under {@code source}. */
    private boolean pour(BlockPos source) {
        BlockPos floor = source.add(0, -1, 0);
        Vec3d eyes = mc.player.getEyePosition(1.0F);
        HitResult hit =
                BuilderPlacer.rayTrace(eyes, RotationUtils.serverRotations[0], RotationUtils.serverRotations[1]);
        boolean aimed = BuilderPlacer.hitsFace(hit, floor, Direction.UP)
                && Math.abs(hit.facePos.x - floor.getX() - .5) < .3
                && Math.abs(hit.facePos.z - floor.getZ() - .5) < .3;
        // The server looks along its own line. Sneaking eyes are lower on newer servers, then that can hit the side.
        // So only sneaking when there's no other way, after a second.
        this.steadyTicks = aimed ? this.steadyTicks + (mc.player.isSneaking() ? 1 : 10) : 0;
        Vec3d point = aimed ? hit.facePos : topPoint(eyes, floor);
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
            if (!mc.interactionManager.useBlock(mc.player, mc.world, held, floor, Direction.UP, hit.facePos)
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
                        + (point.edge ? .6 : 0)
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
        List<Point> route = new ArrayList<>();
        route.add(best.stand);
        // The last cell itself is replaced by the exact spot in it, except after a jump: land in the middle first.
        if (bestNode.jump) route.add(center(bestNode));
        for (Node node = bestNode.previous; node != null && node.previous != null; node = node.previous)
            route.add(center(node));
        Collections.reverse(route);
        this.path = route;
        this.startStep(0);
        return true;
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
            if (away < .95 || topPoint(eyes, pos.add(0, -1, 0)) == null) return Double.MAX_VALUE;
            return point.edge ? 5 : 0;
        }
        if (!this.staysUp(point, pos) || visiblePoint(eyes, pos) == null) return Double.MAX_VALUE;
        double extra = this.wayHome(point, pos, node.feet, home);
        // Digging with your head under water takes five times as long.
        if (extra < DROP_COST && underWater(eyes)) extra += 4;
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

    private static Vec3d topPoint(Vec3d eyes, BlockPos floor) {
        return facePoint(eyes, floor, Direction.UP);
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
            boolean there = Math.abs(next.y - mc.player.y) < .3 && distance < (last ? .06 : .3);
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
    private void steer(Point target, boolean allowed) {
        if (mc.player.onGround) {
            BlockPos cell = this.standingCell();
            if (cell != null) this.lastSafe = cell;
        }
        if (!allowed) return;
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
        boolean last = target == null || this.step == this.path.size() - 1;
        int chosen = this.best(x, z, floor, this.sneakTicks > 0, 2, last ? .04 : .3);
        if (chosen == SNEAK && mc.player.isInWater() && this.lastSafe != null && this.stalled > 6) {
            // Pushed against the edge, where sneaking is too weak to get back: swim.
            int leap = this.leap(center(new Node(this.lastSafe, null, 0, false)));
            if (leap != 0) {
                this.jumping = true;
                this.keys = this.leapKeys = leap;
                return;
            }
        }
        if ((chosen & SNEAK) != 0 && this.sneakTicks == 0)
            this.sneakTicks = ThreadLocalRandom.current().nextInt(2, 4);
        this.keys = chosen;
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
        double bestDistance = .65;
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
