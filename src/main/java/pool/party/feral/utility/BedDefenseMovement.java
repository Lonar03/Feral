package pool.party.feral.utility;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.Input;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.options.GameOptions;
import net.minecraft.client.options.KeyBinding;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorKeyBinding;

/** Local, bounded movement and exit checks. No movement is applied by this class. */
public final class BedDefenseMovement {
    private static final double STEP = .5, EPSILON = 1.0E-5;
    private static final int RADIUS = 12;
    private static final int ROUTE_COMPARISONS = 48;
    private static final Comparator<Node> CHEAPEST =
            Comparator.<Node>comparingDouble(n -> n.cost).thenComparingInt(n -> n.order);
    public static final int BACK = 2;
    public static final int JUMP = 16;
    private static final int FORWARD = 1, LEFT = 4, RIGHT = 8, SPRINT = 32;
    private static final int[][] DIRECTIONS = {{1, 0}, {0, 1}, {-1, 0}, {0, -1}, {1, 1}, {-1, 1}, {-1, -1}, {1, -1}};
    private static final int[] KEY_CHOICES = {
        0, FORWARD, BACK, LEFT, RIGHT, FORWARD | LEFT, FORWARD | RIGHT, BACK | LEFT, BACK | RIGHT
    };
    private static final double[] FACE_OFFSETS = {.5, .2, .8};
    private static final double[] JUMP_STRIDES = {.21, .15, .09, .065};
    private final Minecraft mc = Minecraft.getInstance();
    private final LocalClientPlayerEntity player = this.mc.player;
    private final Box start = this.player.getShape();
    private final int ticks;
    private final int manualKeys;
    private Box occupied;
    private List<Box> terrain;
    private Map<Long, List<Box>> terrainTiles;
    private final List<BlockPos> bed;

    public BedDefenseMovement(int ticks, boolean jump, List<BlockPos> bed) {
        this.ticks = ticks;
        this.bed = bed;
        this.manualKeys = (jump ? JUMP : 0)
                | pressed(this.mc.options.forwardKey, FORWARD)
                | pressed(this.mc.options.backKey, BACK)
                | pressed(this.mc.options.leftKey, LEFT)
                | pressed(this.mc.options.rightKey, RIGHT)
                | pressed(this.mc.options.sprintKey, SPRINT);
    }

    private static int pressed(KeyBinding key, int flag) {
        return key.isPressed() ? flag : 0;
    }

    private SimulatedPlayer simulate(int keys) {
        boolean sneak = this.mc.options.sneakKey.isPressed();
        float axis = sneak ? .3F : 1F;
        Input input = new Input();
        input.sneaking = sneak;
        input.jumping = (keys & JUMP) != 0;
        input.movementForward = axis * (Integer.bitCount(keys & FORWARD) - Integer.bitCount(keys & BACK));
        input.movementSideways = axis * (Integer.bitCount(keys & LEFT) - Integer.bitCount(keys & RIGHT));
        RotationHelper rotations = RotationHelper.get();
        Float yaw = rotations.fixMovement() ? rotations.getServerYaw() : null;
        if (yaw != null && !rotations.ownsServerRelativeMovement()) {
            RotationHelper.remapMovement(input, this.player.yaw, yaw);
        }
        SimulatedPlayer sim = SimulatedPlayer.fromClientPlayer(input);
        if (yaw != null) sim.rotationYaw = yaw;
        sim.setSprintRequested((keys & SPRINT) != 0 || this.player.isSprinting());
        return sim;
    }

    private Box envelope(int keys) {
        SimulatedPlayer sim = this.simulate(keys);
        Box envelope = this.start;
        int horizon = (keys & JUMP) != 0 && (this.manualKeys & JUMP) == 0 ? Math.max(this.ticks, 12) : this.ticks;
        for (int i = 0; i < horizon; i++) {
            sim.tick();
            envelope = envelope.union(sim.box);
            if ((this.manualKeys & JUMP) == 0) sim.movementInput.jumping = false;
        }
        return envelope.grown(.025, 0, .025);
    }

    private Box occupied() {
        if (this.occupied == null) this.occupied = this.envelope(this.manualKeys);
        return this.occupied;
    }

    public boolean overlapsPlayer(BlockPos target) {
        Box block = BuilderPlacer.blockBox(target);
        return this.start.intersects(block) || this.occupied().intersects(block);
    }

    public boolean overlapsPlayer(BlockPos target, Step step, int keys) {
        Box block = BuilderPlacer.blockBox(target);
        return step != null
                        && sweep(
                                        this.start,
                                        this.start.moved(
                                                step.x - this.player.x,
                                                step.y - this.start.minY,
                                                step.z - this.player.z),
                                        step.jump)
                                .grown(.035, 0, .035)
                                .intersects(block)
                || this.envelope(keys | this.manualKeys).intersects(block);
    }

    private static Box sweep(Box from, Box to, boolean jump) {
        Box box = from.union(to);
        return jump ? box.expanded(0, Math.max(0, from.minY + 1.26 - Math.max(from.minY, to.minY)), 0) : box;
    }

    public boolean cutsOffExit(BlockPos target) {
        Box block = BuilderPlacer.blockBox(target);
        return block.intersects(this.occupied().grown(2.1, .55, 2.1)) && !this.hasExit(block) && this.hasExit(null);
    }

    private boolean hasExit(Box block) {
        return this.straightExit(block) || this.route(block, null, null, null) != null;
    }

    // Prove an ordinary flat exit before allocating the search frontier. Harder layouts still use the full search.
    private boolean straightExit(Box extra) {
        Box margin = extra == null ? null : extra.grown(.35, 0, .35);
        for (int[] direction : DIRECTIONS) {
            double dx = direction[0] * STEP, dz = direction[1] * STEP;
            int steps = dx != 0 && dz != 0 ? 4 : 5;
            Box end = this.start.moved(dx * steps, 0, dz * steps);
            if (margin != null && end.intersects(margin)) continue;
            Box from = this.start;
            for (int i = 0; i < steps; i++) {
                Box next = this.landing(from, dx, dz, extra);
                if (next == null || next.minY != this.start.minY || !this.walkable(from, next, dx, dz, extra)) break;
                if (i == steps - 1) return true;
                from = next;
            }
        }
        return false;
    }

    /** Choose actual key combinations by predicting normal acceleration, jumps and collision. */
    private int keysFor(Step step, boolean cruise, boolean allowJump, boolean allowSprintHop) {
        boolean jump = allowJump && step.jump && this.player.onGround;
        if (step.hop) return jump ? JUMP : 0;
        int best = 0;
        double bestScore = Double.POSITIVE_INFINITY;
        boolean avoidBed = this.bed != null && !this.touchesBed(this.start);
        for (int keys : KEY_CHOICES) {
            int candidate = keys | (jump ? JUMP : 0);
            SimulatedPlayer sim = this.simulate(candidate | this.manualKeys);
            boolean trySprint =
                    !sim.isSprinting() && !sim.movementInput.sneaking && sim.movementInput.movementForward >= .8F;
            for (; ; ) {
                double score = this.scoreStep(sim, step, cruise, avoidBed, bestScore);
                if (score < bestScore) {
                    bestScore = score;
                    best = candidate;
                }
                if (!trySprint) break;
                trySprint = false;
                candidate |= SPRINT;
                sim = this.simulate(candidate | this.manualKeys);
            }
        }
        if (allowSprintHop
                && !step.jump
                && this.player.onGround
                && best != 0
                && !this.mc.options.sneakKey.isPressed()) {
            double dx = step.x - this.player.x, dz = step.z - this.player.z, distance = Math.hypot(dx, dz);
            if (distance >= 1.5 && Math.abs(step.y - this.start.minY) < .08) {
                SimulatedPlayer run = this.simulate(best | SPRINT | this.manualKeys);
                if (run.movementInput.movementForward >= .8F
                        && this.fasterHop(run, best, step, dx / distance, dz / distance, distance))
                    return best | SPRINT | JUMP;
            }
        }
        return best;
    }

    /** Compare a full landing against running for the same ticks, without touching the real player. */
    private boolean fasterHop(SimulatedPlayer run, int keys, Step step, double ux, double uz, double distance) {
        SimulatedPlayer hop = this.simulate(keys | SPRINT | JUMP | this.manualKeys);
        for (int i = 0; i < 12; i++) {
            double beforeY = hop.box.minY;
            double rise = hop.motionY;
            hop.tick();
            if (hop.isCollidedHorizontally || (rise >= .005 && hop.box.minY - beforeY < rise - EPSILON)) return false;
            if (i == 0 && (!hop.isSprinting() || hop.onGround || hop.box.minY - beforeY < .41)) return false;
            hop.movementInput.jumping = false;
            double x = centerX(hop.box) - this.player.x, z = centerZ(hop.box) - this.player.z;
            double progress = x * ux + z * uz;
            if (Math.abs(x * uz - z * ux) > .24
                    || progress > distance + .15
                    || this.bed != null && this.touchesBed(hop.box)) return false;
            if (hop.onGround) {
                if (Math.abs(hop.box.minY - step.y) >= .08) return false;
                for (int tick = 0; tick <= i; tick++) run.tick();
                double runProgress = (centerX(run.box) - this.player.x) * ux + (centerZ(run.box) - this.player.z) * uz;
                return progress > runProgress + .12;
            }
        }
        return false;
    }

    private double scoreStep(SimulatedPlayer sim, Step step, boolean cruise, boolean avoidBed, double best) {
        sim.tick();
        boolean collision = sim.isCollidedHorizontally, onBed = avoidBed && this.touchesBed(sim.box);
        double penalty = step.jump ? 3 : .7;
        if ((collision ? penalty : 0) + (onBed ? 2 : 0) >= best) return best;
        sim.movementInput.jumping = false;
        sim.tick();
        double dx = step.x - centerX(sim.box), dz = step.z - centerZ(sim.box);
        double score = dx * dx + dz * dz;
        if (!cruise) {
            double stopX = dx - sim.motionX, stopZ = dz - sim.motionZ;
            score += .45 * (stopX * stopX + stopZ * stopZ);
        }
        collision |= sim.isCollidedHorizontally;
        if (step.jump && !sim.onGround && sim.motionY > 0 && (!collision || avoidBed && !onBed)) {
            // Check the next ascent tick too, before the feet have cleared a full block.
            sim.tick();
            collision |= sim.isCollidedHorizontally;
        }
        if (collision) score += penalty;
        if (onBed || avoidBed && this.touchesBed(sim.box)) score += 2;
        return score;
    }

    /** Feed key states only during the ordinary local movement tick. Never change input axes or player motion. */
    public static void withKeys(int keys, Runnable tick) {
        GameOptions options = Minecraft.getInstance().options;
        KeyBinding[] bindings = {
            options.forwardKey,
            options.backKey,
            options.leftKey,
            options.rightKey,
            options.jumpKey,
            options.sprintKey,
            options.sneakKey
        };
        int changed = 0;
        try {
            for (int i = 0; i < bindings.length; i++) {
                int flag = 1 << i;
                if ((keys & flag) != 0 && !bindings[i].isPressed()) {
                    ((IAccessorKeyBinding) bindings[i]).setPressed(true);
                    changed |= flag;
                }
            }
            tick.run();
        } finally {
            for (int i = 0; i < bindings.length; i++) {
                if ((changed & 1 << i) != 0) ((IAccessorKeyBinding) bindings[i]).setPressed(false);
            }
        }
    }

    private List<Box> terrain() {
        if (this.terrain == null) {
            this.terrain = this.mc.world.getCollisions(this.player, this.start.grown(7, 3.5, 7));
        }
        return this.terrain;
    }

    /** Tile only the current tick's vanilla collision boxes; include a halo for sweeps across tile edges. */
    private List<Box> terrain(Box swept) {
        int x = (int) Math.floor(centerX(swept) / 2), z = (int) Math.floor(centerZ(swept) / 2);
        int left = x * 2 - 2, front = z * 2 - 2, right = left + 6, back = front + 6;
        if (swept.minX < left || swept.maxX > right || swept.minZ < front || swept.maxZ > back) return this.terrain();
        if (this.terrainTiles == null) this.terrainTiles = new HashMap<>();
        long key = (long) x << 32 | (z & 0xffffffffL);
        return this.terrainTiles.computeIfAbsent(key, ignored -> {
            // A travel route can extend beyond the six-block placement search.
            if (this.ticks == 0) {
                double y = this.start.minY;
                return this.mc.world.getCollisions(this.player, new Box(left, y - 3.5, front, right, y + 5, back));
            }
            List<Box> nearby = new ArrayList<>();
            for (Box box : this.terrain()) {
                if (box.maxX >= left && box.minX <= right && box.maxZ >= front && box.minZ <= back) nearby.add(box);
            }
            return nearby;
        });
    }

    private Deque<Step> route(Box extra, BlockPos target, Navigator navigator, Lookahead ahead) {
        boolean escape = target == null;
        boolean lead = ahead != null;
        if (!escape && ahead == null && navigator.future.length != 0) {
            ahead = this.lookahead(target, navigator.future);
        }
        PriorityQueue<Node> open = new PriorityQueue<>(CHEAPEST);
        Map<Integer, Double> visited = new HashMap<>();
        open.add(new Node(0, 0, this.start, null, null, 0, 0, ahead == null ? 0 : ahead.baseline));
        visited.put(key(0, 0, this.start.minY), 0.0);
        boolean seek = !escape && !lead;
        Box placement = seek ? BuilderPlacer.blockBox(target).grown(.05, 0, .05) : null;
        List<Vec3d> faces = seek ? ahead == null ? this.attachmentPoints(target, null, 0) : ahead.faces.get(0) : null;
        if (seek && faces.isEmpty()) return null;
        Node fallback = null, goal = null;
        double reach = this.mc.interactionManager.getReach();
        Box exitMargin = escape && extra != null ? extra.grown(.35, 0, .35) : null;
        double initialDistance = seek ? this.distanceTo(target, this.start) : 0;
        double approach = seek ? Math.min(initialDistance - .65, navigator.closest) : 0;
        double fallbackScore = Double.POSITIVE_INFINITY;
        int checked = 0, order = 0, afterGoal = 0, radius = lead ? 6 : escape ? 7 : RADIUS;
        Step hop = seek ? new Step(this.player.x, this.start.minY, this.player.z, true, true) : null;
        double hopCost = hop == null || navigator.rejected(hop, false)
                ? Double.POSITIVE_INFINITY
                : this.placementHop(target, placement, faces, reach);
        // The hop serves the queue head only, so apply the same prefix penalty as a single-block stance.
        double goalScore = hopCost + (seek && ahead != null ? 1.65 * (ahead.positions.length - 1) : 0);
        while (!open.isEmpty() && checked++ < (lead || escape ? 160 : 480)) {
            Node from = open.remove();
            if (from.cost > visited.get(key(from.x, from.z, from.box.minY))) continue;
            if (from.cost >= goalScore || goal != null && ++afterGoal > ROUTE_COMPARISONS) break;
            if (escape) {
                double d2 = (from.x * from.x + from.z * from.z) * STEP * STEP;
                if (d2 >= 6.25 && (exitMargin == null || !from.box.intersects(exitMargin))) return path(from);
            } else if (from.step != null && !navigator.rejected(from.step, false)) {
                boolean outside = seek && !from.box.intersects(placement);
                int ready = from.ready;
                boolean canPlace = ahead != null
                        ? ready > (lead ? ahead.baseline : 0)
                        : outside && this.canSeeAttachment(target, from.box, faces, reach, null, 0);
                if (canPlace) {
                    if (ahead == null) return path(from);
                    // Prefer more ordered blocks unless the extra travel outweighs them.
                    double score = from.cost + 1.65 * (ahead.positions.length - ready);
                    if (score < goalScore && ready > 1) score += ahead.turnCost(from.box, ready);
                    if (score < goalScore) {
                        goal = from;
                        goalScore = score;
                    }
                    if (score == from.cost) break;
                } else if (outside) {
                    double distance = this.distanceTo(target, from.box);
                    double score = distance + from.cost * .23;
                    if (initialDistance > reach && distance < approach && score < fallbackScore) {
                        fallbackScore = score;
                        fallback = from;
                    } else if (fallback == null && this.start.intersects(placement)) {
                        fallback = from;
                    }
                }
            }
            for (int[] direction : DIRECTIONS) {
                int limit = direction[0] == 0 || direction[1] == 0 ? 4 : 2;
                for (int length = 1; length <= limit; length++) {
                    int x = from.x + length * direction[0], z = from.z + length * direction[1];
                    if (Math.abs(x) > radius || Math.abs(z) > radius) break;
                    double dx = (x - from.x) * STEP, dz = (z - from.z) * STEP;
                    Box destination = this.landing(from.box, dx, dz, extra);
                    if (destination == null) continue;
                    boolean jump = !this.walkable(from.box, destination, dx, dz, extra);
                    if (length > 1 && !jump) continue;
                    double distance = Math.hypot(dx, dz);
                    double cost = from.cost + (jump ? Math.max(1.20, distance + .35) : distance);
                    int key = key(x, z, destination.minY);
                    if (cost >= visited.getOrDefault(key, Double.POSITIVE_INFINITY)) continue;
                    if (jump && !this.canJump(from.box, destination, dx, dz, extra)) continue;
                    Step step = new Step(centerX(destination), destination.minY, centerZ(destination), jump, false);
                    if (navigator != null && navigator.rejected(step, true)) continue;
                    int ready = ahead == null ? 0 : ahead.at(key, destination);
                    if (lead && (ready < from.ready || !ahead.keepsPrefix(from, destination, dx, dz, jump))) continue;
                    visited.put(key, cost);
                    open.add(new Node(x, z, destination, from, step, cost, ++order, ready));
                }
            }
        }
        if (escape) return null;
        if (goal != null) {
            if (goal.ready > 1) navigator.preparedThrough = ahead.positions[goal.ready - 1];
            return path(goal);
        }
        if (Double.isFinite(hopCost)) {
            Deque<Step> path = new ArrayDeque<>();
            path.add(hop);
            return path;
        }
        return lead || fallback == null ? null : path(fallback);
    }

    private double placementHop(BlockPos target, Box placement, List<Vec3d> faces, double reach) {
        if (!this.player.onGround
                || this.start.intersects(placement)
                || this.canSeeAttachment(target, this.start, faces, reach, null, 0)) return Double.POSITIVE_INFINITY;
        SimulatedPlayer sim = this.simulate(this.manualKeys | JUMP);
        double cost = Double.POSITIVE_INFINITY;
        int visible = 0;
        for (int tick = 1; tick <= 13; tick++) {
            Box before = sim.box;
            double rise = sim.motionY;
            sim.tick();
            if (before.union(sim.box).intersects(placement)
                    || sim.isCollidedHorizontally
                    || (tick == 1
                            ? sim.box.minY - before.minY < .41
                            : rise >= .005 && sim.box.minY - before.minY < rise - EPSILON)) break;
            if (sim.onGround) {
                // Count only hops that can land safely on the same floor after placing the block.
                if (Math.abs(sim.box.minY - this.start.minY) < .08 && (this.bed == null || !this.touchesBed(sim.box)))
                    return cost;
                break;
            }
            sim.movementInput.jumping = false;
            if (this.canSeeAttachment(target, sim.box, faces, reach, null, 0)) {
                if (++visible == Math.max(2, this.ticks) && !Double.isFinite(cost)) cost = Math.max(1.2, tick * .18);
            } else {
                visible = 0;
            }
        }
        return Double.POSITIVE_INFINITY;
    }

    private Lookahead lookahead(BlockPos target, BlockPos[] future) {
        BlockPos[] positions = new BlockPos[future.length + 1];
        positions[0] = target;
        System.arraycopy(future, 0, positions, 1, future.length);
        return new Lookahead(positions);
    }

    private static Deque<Step> path(Node node) {
        Deque<Step> result = new ArrayDeque<>();
        Node end = null;
        for (; node.step != null; node = node.previous) {
            Node before = node.previous;
            if (end != null
                    && !end.step.jump
                    && !node.step.jump
                    && end.ready == node.ready
                    && end.box.minY == node.box.minY
                    && node.box.minY == before.box.minY
                    && sameHeading(before.x, node.x, end.x)
                    && sameHeading(before.z, node.z, end.z)
                    && Math.max(Math.abs(end.x - before.x), Math.abs(end.z - before.z)) <= 7) continue;
            result.addFirst(node.step);
            end = node;
        }
        return result;
    }

    private static boolean sameHeading(int from, int middle, int to) {
        return Integer.signum(middle - from) == Integer.signum(to - middle);
    }

    /** A short walk to a pickup or an unobstructed interaction position. Expand a few cells per tick. */
    public static final class Route {
        private final BedDefenseMovement motion = new BedDefenseMovement(0, false, null);
        private final Vec3d goal;
        private final double radius;
        private Map<Integer, Double> costs;
        private PriorityQueue<Node> open;
        private int checked, order;

        public Route(Vec3d goal, double radius) {
            this.goal = goal;
            this.radius = radius;
        }

        private static int cell(int x, int z, Box box) {
            return (x + 32) | (z + 32) << 6 | (int) Math.round(box.minY * 16) << 12;
        }

        private double distance(Box box) {
            return Math.hypot(centerX(box) - this.goal.x, centerZ(box) - this.goal.z);
        }

        private void add(int x, int z, Box box, Node from, boolean jump, double cost) {
            int key = cell(x, z, box);
            this.costs.put(key, cost);
            Step step = from == null ? null : new Step(centerX(box), box.minY, centerZ(box), jump, false);
            this.open.add(new Node(x, z, box, from, step, cost + this.distance(box), ++this.order, 0));
        }

        private boolean reached(Box box) {
            if (this.distance(box) > this.radius || Math.abs(box.minY - this.goal.y) > 2.5) return false;
            if (this.radius < 1) return Math.abs(box.minY - this.goal.y) <= 1.5;
            Vec3d eye = new Vec3d(centerX(box), box.minY + this.motion.player.getEyeHeight(), centerZ(box));
            HitResult hit = this.motion.mc.world.rayTrace(eye, this.goal, false, true, false);
            return hit == null;
        }

        // Skip bends only when the whole player fits and there is floor along the shortcut.
        private boolean straight(Box from, Box to) {
            // A generator floor is one half-step down. Keep the same four-corner support check.
            if (from.minY != to.minY && !(this.radius < 1 && from.minY - to.minY == .5)) return false;
            double dx = to.minX - from.minX, dz = to.minZ - from.minZ;
            int n = (int) Math.ceil(Math.hypot(dx, dz) * 4);
            for (int i = 1; i <= n; i++) {
                double margin = from == this.motion.start && i == 1 ? 0 : .1;
                Box at = from.moved(dx * i / n, 0, dz * i / n).grown(margin, 0, margin);
                int floor = 0;
                for (Box b : this.motion.terrain(at)) {
                    if (at.intersects(b)) return false;
                    if (b.maxY != at.minY && b.maxY != to.minY) continue;
                    int sides = (b.minX <= at.minX && b.maxX >= at.minX ? 1 : 0)
                            | (b.minX <= at.maxX && b.maxX >= at.maxX ? 2 : 0);
                    if (b.minZ <= at.minZ && b.maxZ >= at.minZ) floor |= sides;
                    if (b.minZ <= at.maxZ && b.maxZ >= at.maxZ) floor |= sides << 2;
                }
                if (floor != 15) return false;
            }
            return true;
        }

        private Deque<Step> waypoints(Node end) {
            Deque<Step> path = new ArrayDeque<>();
            if (end.step == null) path.add(new Step(centerX(end.box), end.box.minY, centerZ(end.box), false, false));
            while (end.step != null) {
                path.addFirst(end.step);
                if (!end.step.jump && this.straight(this.motion.start, end.box)) break;
                Node before = end.previous;
                while (before.previous != null
                        && !before.step.jump
                        && !end.step.jump
                        && this.straight(before.previous.box, end.box)) before = before.previous;
                end = before;
            }
            return path;
        }

        // null = more work, empty = unreachable. Only the waypoints survive the search.
        public Deque<Step> plan(int budget) {
            Box start = this.motion.start;
            if (this.checked == 0) {
                double distance = this.distance(start);
                double scale = this.radius < 1 ? 1 : Math.max(0, 1 - (this.radius - .15) / Math.max(distance, .01));
                Box end =
                        start.moved((this.goal.x - centerX(start)) * scale, 0, (this.goal.z - centerZ(start)) * scale);
                if (this.radius < 1 && start.minY - this.goal.y == .5) end = end.moved(0, -.5, 0);
                if (this.reached(end) && this.straight(start, end)) {
                    Deque<Step> direct = new ArrayDeque<>();
                    direct.add(new Step(centerX(end), end.minY, centerZ(end), false, false));
                    return direct;
                }
                this.costs = new HashMap<>();
                this.open = new PriorityQueue<>(CHEAPEST);
                this.add(0, 0, start, null, false, 0);
            }
            while (!this.open.isEmpty() && this.checked < 384) {
                if (budget-- == 0) return null;
                this.checked++;
                Node from = this.open.remove();
                double cost = this.costs.get(cell(from.x, from.z, from.box));
                if (from.cost > cost + this.distance(from.box) + EPSILON) continue;
                if (this.reached(from.box)) return this.waypoints(from);
                for (int[] direction : DIRECTIONS) {
                    int x = from.x + direction[0], z = from.z + direction[1];
                    if (Math.abs(x) > 24 || Math.abs(z) > 24) continue;
                    double dx = Math.floor(centerX(start)) + .5 + x - centerX(from.box);
                    double dz = Math.floor(centerZ(start)) + .5 + z - centerZ(from.box);
                    Box to = this.motion.landing(from.box, dx, dz, null);
                    if (to == null) continue;
                    boolean jump = to.minY > from.box.minY + this.motion.player.stepHeight + EPSILON;
                    double next = cost + Math.hypot(dx, dz) + (jump ? 1.6 : 0);
                    if (next >= this.costs.getOrDefault(cell(x, z, to), Double.POSITIVE_INFINITY)) continue;
                    if (direction[0] * direction[1] != 0) {
                        if (!this.straight(from.box, to)) continue;
                    } else if (jump) {
                        // A single adjacent riser needs headroom over both footprints, not a gap jump.
                        if (!this.motion.clear(from.box.expanded(0, 1.26, 0), null)
                                || !this.motion.clear(to.expanded(0, 1.26 + from.box.minY - to.minY, 0), null))
                            continue;
                    } else if (!this.motion.walkable(from.box, to, dx, dz, null)) continue;
                    this.add(x, z, to, from, jump, next);
                }
            }
            return new ArrayDeque<>();
        }
    }

    public static boolean supported(double x, double z) {
        return supported(x, z, .1);
    }

    public static boolean supported(double x, double z, double depth) {
        Minecraft mc = Minecraft.getInstance();
        double y = mc.player.y;
        Box floor = new Box(x - .04, y - depth, z - .04, x + .04, y, z + .04);
        return !mc.world.getCollisions(mc.player, floor).isEmpty();
    }

    /** Project the remaining distance after coasting onto the eight ordinary movement key combinations. */
    public static int steer(double x, double z, float yaw) {
        LocalClientPlayerEntity p = Minecraft.getInstance().player;
        double dx = x - p.x - 2.2 * p.velocityX, dz = z - p.z - 2.2 * p.velocityZ;
        if (dx * dx + dz * dz < .0121) return 0;
        double angle = Math.toRadians(yaw), sin = Math.sin(angle), cos = Math.cos(angle);
        double forward = dz * cos - dx * sin, left = dx * cos + dz * sin;
        int keys = Math.abs(forward) > .4142 * Math.abs(left) ? (forward > 0 ? FORWARD : BACK) : 0;
        if (Math.abs(left) > .4142 * Math.abs(forward)) keys |= left > 0 ? LEFT : RIGHT;
        return keys;
    }

    private Box landing(Box from, double dx, double dz, Box extra) {
        Box nominal = from.moved(dx, 0, dz);
        double floor = Double.NEGATIVE_INFINITY;
        double bottom = from.minY - 1.01, top = from.minY + 1.01;
        for (Box block : this.terrain(nominal)) {
            if (isSupport(block, nominal, bottom, top)) floor = Math.max(floor, block.maxY);
        }
        if (extra != null && isSupport(extra, nominal, bottom, top)) floor = Math.max(floor, extra.maxY);
        if (floor == Double.NEGATIVE_INFINITY || Math.abs(floor - this.start.minY) > 2.1) {
            return null;
        }
        double rise = floor - from.minY;
        Box next = nominal.moved(0, rise, 0);
        if (this.bed != null && touchesBed(next) && !touchesBed(from)) {
            return null;
        }
        return this.clear(next, extra) ? next : null;
    }

    private static boolean isSupport(Box block, Box feet, double minY, double maxY) {
        return block.maxY <= maxY && block.maxY >= minY && overFootprint(block, feet);
    }

    private boolean walkable(Box from, Box next, double dx, double dz, Box extra) {
        double rise = next.minY - from.minY;
        if (rise > this.player.stepHeight + .001) return false;
        double lift = Math.max(0, rise);
        Box crossed = this.clip(from, dx, lift, dz, extra);
        return Math.abs(crossed.minX - next.minX) < EPSILON
                && Math.abs(crossed.minZ - next.minZ) < EPSILON
                && Math.abs(crossed.minY - from.minY - lift) < EPSILON;
    }

    private boolean canJump(Box from, Box landing, double dx, double dz, Box extra) {
        double distance = Math.hypot(dx, dz);
        double headroom = Math.max(0, from.minY + 1.26 - landing.minY);
        if (distance < EPSILON || !this.clear(landing.expanded(0, headroom, 0), extra)) return false;
        for (double speed : JUMP_STRIDES) {
            double stride = speed / distance;
            double capX = Math.abs(dx * stride), capZ = Math.abs(dz * stride);
            double vy = .42;
            Box box = from;
            for (int tick = 0; tick < 12; ++tick) {
                double mx = Math.copySign(Math.min(Math.abs(landing.minX - box.minX), capX), dx);
                double mz = Math.copySign(Math.min(Math.abs(landing.minZ - box.minZ), capZ), dz);
                Box next = this.clip(box, mx, vy, mz, extra);
                if (Math.abs(next.minX - box.minX - mx) > EPSILON
                        || Math.abs(next.minZ - box.minZ - mz) > EPSILON
                        || (vy > 0 && next.minY - box.minY < vy - EPSILON)) break;
                if (next.minY >= landing.minY - EPSILON
                        && Math.abs(next.minX - landing.minX) < EPSILON
                        && Math.abs(next.minZ - landing.minZ) < EPSILON
                        && this.clear(next.union(landing), extra)) return true;
                if (vy < 0 && (next.minY < landing.minY - EPSILON || next.minY - box.minY > vy + EPSILON)) break;
                box = next;
                vy = (vy - .08) * .98;
            }
        }
        return false;
    }

    private Box clip(Box box, double x, double y, double z, Box extra) {
        List<Box> terrain = this.terrain(box.expanded(x, 0, z));
        y = BlockUtils.clipY(box, terrain, extra == null ? y : extra.intersectY(box, y));
        if (y != 0) box = box.moved(0, y, 0);
        x = BlockUtils.clipX(box, terrain, extra == null ? x : extra.intersectX(box, x));
        if (x != 0) box = box.moved(x, 0, 0);
        z = BlockUtils.clipZ(box, terrain, extra == null ? z : extra.intersectZ(box, z));
        return z == 0 ? box : box.moved(0, 0, z);
    }

    private boolean touchesBed(Box box) {
        for (BlockPos half : this.bed) {
            Box bedBox = BuilderPlacer.blockBox(half);
            if (box.intersects(bedBox)
                    || Math.abs(box.minY - (half.getY() + .5625)) < .03 && overFootprint(bedBox, box)) {
                return true;
            }
        }
        return false;
    }

    private boolean clear(Box box, Box extra) {
        if (extra != null && box.intersects(extra)) {
            return false;
        }
        for (Box obstacle : this.terrain(box)) {
            if (box.intersects(obstacle)) {
                return false;
            }
        }
        return true;
    }

    private List<Vec3d> attachmentPoints(BlockPos target, Lookahead ahead, int previous) {
        List<Vec3d> points = new ArrayList<>();
        for (Direction face : Direction.values()) {
            BlockPos support = target.offset(face);
            BlockState state = this.mc.world.getBlockState(support);
            Box shape = state.getBlock().getCollisionShape(this.mc.world, support, state);
            for (int i = 0; i < previous; i++) {
                if (support.equals(ahead.positions[i])) {
                    shape = ahead.blocks[i];
                    break;
                }
            }
            if (shape == null) continue;
            int dx = face.getOffsetX(), dy = face.getOffsetY(), dz = face.getOffsetZ();
            for (double u : FACE_OFFSETS) {
                for (double v : FACE_OFFSETS) {
                    points.add(new Vec3d(
                            sample(shape.minX, shape.maxX, dx, u),
                            sample(shape.minY, shape.maxY, dy, dz == 0 ? u : v),
                            sample(shape.minZ, shape.maxZ, dz, v)));
                }
            }
        }
        return points;
    }

    private static double sample(double min, double max, int direction, double across) {
        return min + (max - min) * (direction == 0 ? across : direction > 0 ? .03 : .97);
    }

    private boolean canSeeAttachment(
            BlockPos target, Box feet, List<Vec3d> points, double reach, Lookahead ahead, int previous) {
        if (this.bed != null && this.touchesBed(feet)) return false;
        Vec3d eyes = new Vec3d(centerX(feet), feet.minY + this.player.getEyeHeight(), centerZ(feet));
        for (Vec3d point : points) {
            if (eyes.squaredDistanceTo(point) >= reach * reach) continue;
            HitResult hit = this.mc.world.rayTrace(eyes, point, false, false, true);
            boolean valid = BuilderPlacer.isPlacementHit(hit, target);
            double distance = previous == 0 || hit == null || hit.type != HitResult.Type.BLOCK
                    ? Double.POSITIVE_INFINITY
                    : eyes.squaredDistanceTo(hit.facePos);
            for (int i = 0; i < previous; i++) {
                HitResult virtual = ahead.blocks[i].clip(eyes, point);
                if (virtual == null) continue;
                double entry = eyes.squaredDistanceTo(virtual.facePos);
                if (entry < distance) {
                    distance = entry;
                    valid = ahead.positions[i].offset(virtual.face).equals(target);
                }
            }
            if (valid) return true;
        }
        return false;
    }

    /** Keep the currently placeable prefix reachable; test future faces with earlier blocks in place. */
    private final class Lookahead {
        private final BlockPos[] positions;
        private final Box[] blocks;
        private final List<List<Vec3d>> faces = new ArrayList<>(4);
        private final Map<Integer, Integer> cachedReach = new HashMap<>();
        private final double reach = mc.interactionManager.getReach();
        private final int baseline;

        Lookahead(BlockPos[] positions) {
            this.positions = positions;
            this.blocks = new Box[this.positions.length];
            for (int i = 0; i < this.positions.length; i++) {
                this.blocks[i] = BuilderPlacer.blockBox(this.positions[i]);
                this.faces.add(attachmentPoints(this.positions[i], this, i));
            }
            this.baseline = this.reachable(start, this.positions.length);
        }

        int reachable(Box feet, int limit) {
            Box margin = feet.grown(.05, 0, .05);
            int i = 0;
            for (; i < limit; i++) {
                if (margin.intersects(this.blocks[i])
                        || !canSeeAttachment(this.positions[i], feet, this.faces.get(i), this.reach, this, i)) break;
            }
            return i;
        }

        int at(int key, Box feet) {
            return this.cachedReach.computeIfAbsent(key, k -> this.reachable(feet, this.positions.length));
        }

        // A bounded turn estimate from block centers, only for a prefix with confirmed placement rays.
        double turnCost(Box feet, int ready) {
            double eyeX = centerX(feet), eyeY = feet.minY + player.getEyeHeight(), eyeZ = centerZ(feet);
            double ax = 0, ay = 0, az = 0, length = 0, cost = 0;
            for (int i = 0; i < ready; i++) {
                BlockPos pos = this.positions[i];
                double x = pos.getX() + .5 - eyeX, y = pos.getY() + .5 - eyeY, z = pos.getZ() + .5 - eyeZ;
                double nextLength = x * x + y * y + z * z;
                if (length > 0 && nextLength > 0) {
                    cost += Math.max(0, 1 - (ax * x + ay * y + az * z) / Math.sqrt(length * nextLength));
                }
                ax = x;
                ay = y;
                az = z;
                length = nextLength;
            }
            return Math.min(.65, .45 * cost);
        }

        boolean keepsPrefix(Node from, Box to, double dx, double dz, boolean jump) {
            Box corridor = sweep(from.box, to, jump).grown(.035, 0, .035);
            for (int i = 0; i < from.ready; i++) {
                if (corridor.intersects(this.blocks[i])) return false;
            }
            Box middle = from.box.moved(dx * .5, jump ? 1.15 : (to.minY - from.box.minY) * .5, dz * .5);
            return this.reachable(middle, from.ready) == from.ready;
        }
    }

    private double distanceTo(BlockPos target, Box box) {
        return Math.sqrt(
                target.squaredDistanceToCenter(centerX(box), box.minY + this.player.getEyeHeight(), centerZ(box)));
    }

    private static boolean overFootprint(Box a, Box b) {
        return a.maxX > b.minX + .03 && a.minX < b.maxX - .03 && a.maxZ > b.minZ + .03 && a.minZ < b.maxZ - .03;
    }

    private static int key(int x, int z, double y) {
        return (x + RADIUS) | (z + RADIUS) << 5 | (int) Math.round(y * 16) << 10;
    }

    private static double centerX(Box box) {
        return (box.minX + box.maxX) * .5;
    }

    private static double centerZ(Box box) {
        return (box.minZ + box.maxZ) * .5;
    }

    public static final class Step {
        public final double x, y, z;
        public final boolean jump;
        private final boolean hop;

        private Step(double x, double y, double z, boolean jump, boolean hop) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.jump = jump;
            this.hop = hop;
        }

        public int travelKeys(float yaw, double fromX, double fromZ) {
            LocalClientPlayerEntity player = Minecraft.getInstance().player;
            // Aim the feet just ahead on the segment so digital strafing cannot drift toward an edge.
            double dx = this.x - fromX, dz = this.z - fromZ, length = Math.hypot(dx, dz);
            double remaining = (this.x - player.x) * dx + (this.z - player.z) * dz;
            double back = length <= 1 ? 0 : Math.max(0, (remaining - length) / (length * length));
            double x = this.x - dx * back, z = this.z - dz * back;
            // A teammate can alter the route while we're in the shop. Check the next stride against live terrain.
            if (player.onGround && this.y == player.y && !supported(x, z)) return -1;
            int keys = steer(x, z, yaw);
            return this.jump && player.onGround && player.y + player.stepHeight < this.y ? keys | JUMP : keys;
        }
    }

    private static final class Node {
        final int x, z, order, ready;
        final Box box;
        final Node previous;
        final Step step;
        final double cost;

        Node(int x, int z, Box box, Node previous, Step step, double cost, int order, int ready) {
            this.x = x;
            this.z = z;
            this.box = box;
            this.previous = previous;
            this.step = step;
            this.cost = cost;
            this.order = order;
            this.ready = ready;
        }
    }

    /** Retain the path across ticks; a failed step or stance is not immediately selected again. */
    public static final class Navigator {
        private static final BlockPos[] NO_FUTURE = new BlockPos[0];
        private final List<Step> failedSteps = new ArrayList<>(), failedStances = new ArrayList<>();
        private BlockPos target, preparedThrough;
        private BlockPos[] future = NO_FUTURE;
        private Deque<Step> path;
        private Step stance, jumpStep;
        private double best, closest;
        private double jumpX, jumpZ;
        private int stalled, retry, aimTicks, leadRetry;
        private boolean escaping, launched, noRoute;

        public void reset() {
            this.jumpStep = null;
            this.resetPath();
        }

        private void resetPath() {
            this.target = null;
            this.future = NO_FUTURE;
            this.clearPath();
            this.stance = null;
            this.failedSteps.clear();
            this.failedStances.clear();
            this.closest = Double.POSITIVE_INFINITY;
            this.retry = this.aimTicks = this.leadRetry = 0;
            this.noRoute = false;
        }

        public void target(BlockPos target, BlockPos... future) {
            if (!target.equals(this.target)) {
                boolean keep = target.equals(this.preparedThrough);
                for (BlockPos next : future) keep |= next.equals(this.preparedThrough);
                if (!keep) {
                    this.resetPath();
                }
                this.target = target;
            }
            this.future = future;
        }

        public boolean followingPath() {
            return this.path != null;
        }

        public Step prepare(BedDefenseMovement motion) {
            if (this.future.length == 0 || !motion.player.onGround) return null;
            if (this.leadRetry > 0) {
                this.leadRetry--;
                return null;
            }
            this.leadRetry = 4;
            Lookahead ahead = motion.lookahead(this.target, this.future);
            if (ahead.baseline == 0 || ahead.baseline == ahead.positions.length) return null;
            this.path = motion.route(null, this.target, this, ahead);
            if (this.path == null) return null;
            this.escaping = this.noRoute = false;
            this.startStep();
            return this.path.peek();
        }

        public boolean aiming(boolean found) {
            if (this.path != null) return false;
            if (!found) this.aimTicks = 0;
            return found && ++this.aimTicks <= 13;
        }

        public boolean hasNoRoute() {
            return this.noRoute;
        }

        public int keysFor(BedDefenseMovement motion, Step step) {
            boolean newJump = this.jumpStep != step;
            boolean optional = newJump
                    && (this.jumpStep == null
                            || Math.hypot(motion.player.x - this.jumpX, motion.player.z - this.jumpZ) >= 1.25);
            return motion.keysFor(step, this.path != null && this.path.size() > 1, newJump, optional);
        }

        public void applied(int keys, LocalClientPlayerEntity player) {
            if ((keys & JUMP) != 0 && player.onGround && this.path != null) {
                this.jumpStep = this.path.peek();
                this.jumpX = player.x;
                this.jumpZ = player.z;
            }
        }

        public Step next(BedDefenseMovement motion, boolean escape) {
            LocalClientPlayerEntity player = motion.player;
            if (this.path != null && escape && !this.escaping && player.onGround) {
                this.clearPath();
                this.stance = null;
            }
            if (this.path != null) {
                Step step = this.path.peek();
                if (step.hop) {
                    if (!player.onGround) this.launched = true;
                    if (!player.onGround || !this.launched && ++this.stalled <= 10) return step;
                    this.remember(this.failedStances, step);
                } else {
                    double horizontal = Math.hypot(player.x - step.x, player.z - step.z);
                    double vertical = Math.abs(motion.start.minY - step.y);
                    if (player.onGround && horizontal < .22 && vertical < .12) {
                        this.path.remove();
                        if (this.path.isEmpty()) {
                            this.clearPath();
                            this.stance = step;
                            this.aimTicks = 0;
                            if (!this.escaping) {
                                this.closest =
                                        Math.min(this.closest, motion.distanceTo(this.target, motion.start) - .35);
                            }
                            return null;
                        }
                        this.startStep();
                        step = this.path.peek();
                        horizontal = Math.hypot(player.x - step.x, player.z - step.z);
                        vertical = Math.abs(motion.start.minY - step.y);
                    }
                    double error = horizontal + (player.onGround ? vertical : 0);
                    if (error < this.best - .018) {
                        this.best = error;
                        this.stalled = 0;
                    }
                    boolean jumped = step.jump && this.jumpStep == step;
                    boolean missedJump = jumped && this.launched && player.onGround;
                    if (jumped && !player.onGround) this.launched = true;
                    if (!missedJump && ++this.stalled <= (player.onGround ? 12 : 24)) {
                        if (!player.onGround) return step;
                        double dx = step.x - player.x, dz = step.z - player.z;
                        Box landing = motion.landing(motion.start, dx, dz, null);
                        if (landing != null
                                && Math.abs(landing.minY - step.y) < .12
                                && (step.jump
                                        ? motion.canJump(motion.start, landing, dx, dz, null)
                                        : motion.walkable(motion.start, landing, dx, dz, null))) return step;
                    }
                    this.remember(this.failedSteps, step);
                }
                this.clearPath();
            }
            if (!player.onGround) return null;
            if (this.retry > 0) {
                this.retry--;
                return null;
            }
            if (this.stance != null && !this.escaping) {
                this.remember(this.failedStances, this.stance);
            } else if (!escape && this.aimTicks > 13) {
                this.remember(this.failedStances, new Step(player.x, motion.start.minY, player.z, false, false));
            }
            this.stance = null;
            this.escaping = escape;
            this.path = motion.route(null, escape ? null : this.target, this, null);
            this.noRoute = this.path == null;
            if (this.noRoute) {
                this.retry = 12;
                return null;
            }
            this.startStep();
            this.aimTicks = 0;
            return this.path.peek();
        }

        private void startStep() {
            this.best = Double.POSITIVE_INFINITY;
            this.stalled = 0;
            this.launched = false;
        }

        private void clearPath() {
            this.path = null;
            this.preparedThrough = null;
        }

        private void remember(List<Step> failed, Step step) {
            if (matches(failed, step)) return;
            if (failed.size() == 12) failed.remove(0);
            failed.add(step);
        }

        private boolean rejected(Step candidate, boolean pathStep) {
            return matches(pathStep ? this.failedSteps : this.failedStances, candidate);
        }

        private static boolean matches(List<Step> failed, Step candidate) {
            for (Step step : failed) {
                if (step.hop == candidate.hop
                        && Math.abs(step.y - candidate.y) < .24
                        && Math.hypot(step.x - candidate.x, step.z - candidate.z) < .39) return true;
            }
            return false;
        }
    }
}
