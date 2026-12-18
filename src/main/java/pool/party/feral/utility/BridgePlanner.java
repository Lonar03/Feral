package pool.party.feral.utility;

import java.util.List;
import net.minecraft.util.math.MathHelper;

/**
 * Looks a few ticks ahead while bridging backwards without sneaking: walks the player with vanilla physics, places a
 * block whenever the side of the last block is under the crosshair, and picks the keys that don't fall off.
 */
public class BridgePlanner {
    public static final double HALF_WIDTH = 0.3, EYE_HEIGHT = 1.62;
    private static final double EPSILON = 1.0E-7, LANE_TOLERANCE = 0.12;
    private static final int WALK_HORIZON = 12, RHYTHM_HORIZON = 13, MIN_HOLD_TICKS = 2;
    private static final int[] SWITCH_TICKS = {2, 3, 4, 6, 8};
    /** How far from its lane a tapped bridge may swing before it counts against a rhythm. */
    private static final double MAX_SWING = 0.42;

    private static final double TIMING_PENALTY = 0.25, FELL_PENALTY = 100;
    private static final int JUMP_CHECK_TICKS = 24, AFTER_JUMP_TICKS = 40, MAX_JUMP_WAIT = 8, JUMP_TICKS = 18;
    private static final int SAFE_TICKS = 4;
    private static final double MAX_CENTER_YAW = 2.5;
    private static final int START_HORIZON = 60, MAX_START_TICKS = 6;
    /** Ticks a jump has to keep going after landing to be worth it. */
    private static final int MIN_LANDED_TICKS = 6;
    /** Plan with a bit of distance to the edges of a block's side. */
    private static final double AIM_MARGIN = 0.04;
    /** Ticks a jump of your own is looked ahead, and how long it has to stay on after landing. */
    private static final int AIR_HORIZON = 22, LANDED_TICKS = 3;

    /** The world as the planner sees it: full blocks and nothing else. */
    public interface World {
        boolean isSolid(int x, int y, int z);

        float slipperiness(int x, int y, int z);
    }

    /** One part of a rhythm: keys held for min to max ticks (0 = can be skipped). */
    public static final class Beat {
        final Keys keys;
        final int min, max;
        final double typical;

        public Beat(Keys keys, int min, int max, double typical) {
            this.keys = keys;
            this.min = min;
            this.max = max;
            this.typical = typical;
        }
    }

    /** When to jump while holding the same keys all the time, and the pitch that keeps the bridge going. */
    public static final class JumpPlan {
        public final float pitch;
        public final boolean jump;

        JumpPlan(float pitch, boolean jump) {
            this.pitch = pitch;
            this.jump = jump;
        }
    }

    /** Keys and pitch for a tick in (or the start of) a jump of your own. */
    public static final class AirPlan {
        public final Keys keys;
        public final float pitch;
        /** Lands back on the bridge. */
        public final boolean safe;

        AirPlan(Keys keys, float pitch, boolean safe) {
            this.keys = keys;
            this.pitch = pitch;
            this.safe = safe;
        }
    }

    /** A set of movement keys. */
    public static final class Keys {
        public final int forward, strafe;

        public Keys(int forward, int strafe) {
            this.forward = forward;
            this.strafe = strafe;
        }

        public boolean sameDirection(Keys other) {
            return other != null && this.forward == other.forward && this.strafe == other.strafe;
        }
    }

    /** What to press now, and how many of the looked-ahead ticks it survives ({@link #safe} = all of them). */
    public static final class Plan {
        public final Keys keys;
        public final int ticks;
        public final boolean safe;

        Plan(Keys keys, int ticks, boolean safe) {
            this.keys = keys;
            this.ticks = ticks;
            this.safe = safe;
        }

        /** Keys that were already checked as part of something longer. */
        public static Plan safe(Keys keys) {
            return new Plan(keys, WALK_HORIZON, true);
        }
    }

    public static final class State {
        public double x, y, z, velocityX, velocityY, velocityZ;
        public boolean onGround;
        public int jumpTicks;
        private int[] placed = new int[24];
        private int placedSize;

        State copy() {
            State copy = new State();
            copy.x = this.x;
            copy.y = this.y;
            copy.z = this.z;
            copy.velocityX = this.velocityX;
            copy.velocityY = this.velocityY;
            copy.velocityZ = this.velocityZ;
            copy.onGround = this.onGround;
            copy.jumpTicks = this.jumpTicks;
            copy.placed = this.placed.clone();
            copy.placedSize = this.placedSize;
            return copy;
        }

        private boolean hasPlaced(int x, int y, int z) {
            for (int i = 0; i < this.placedSize; i += 3)
                if (this.placed[i] == x && this.placed[i + 1] == y && this.placed[i + 2] == z) return true;
            return false;
        }

        private void place(int x, int y, int z) {
            if (this.placedSize == this.placed.length)
                this.placed = java.util.Arrays.copyOf(this.placed, this.placedSize * 2);
            this.placed[this.placedSize++] = x;
            this.placed[this.placedSize++] = y;
            this.placed[this.placedSize++] = z;
        }
    }

    private final World world;
    /** Bridge direction per axis (-1, 0 or 1). Both set = diagonal. */
    public int directionX, directionZ;
    /** Where the player should stay sideways, see {@link #lateral}. */
    public double lane;
    /** Y of the blocks the bridge is made of. */
    public int level;

    public float yaw, pitch;
    public float speed, jumpVelocity;
    public double reach;

    private boolean placing;
    private Beat[] beats;
    private double[] timing;
    private int beat, beatTicks;

    public BridgePlanner(World world) {
        this.world = world;
    }

    /** Sideways position: across a straight bridge, or the offset from the middle line of a diagonal one. */
    public double lateral(double x, double z) {
        if (this.directionX != 0 && this.directionZ != 0) return x * this.directionX - z * this.directionZ;
        return this.directionX != 0 ? z : x;
    }

    private double progress(State state) {
        return state.x * this.directionX + state.z * this.directionZ;
    }

    /** How long holding {@code keys} keeps the player on the bridge, with or without placing blocks meanwhile. */
    public Plan hold(State start, Keys keys, boolean placing) {
        this.placing = placing;
        int ticks = this.simulate(start.copy(), keys, keys, WALK_HORIZON, WALK_HORIZON);
        return new Plan(keys, ticks, ticks == WALK_HORIZON);
    }

    /** Picks keys out of {@code options}; changes them as little as possible. */
    public Plan plan(State start, List<Keys> options, Keys current, int heldTicks) {
        this.placing = true;
        double startProgress = this.progress(start);
        double bestScore = Double.NEGATIVE_INFINITY;
        Keys best = options.get(0);
        int bestTicks = 0;
        for (Keys first : options) {
            for (Keys second : options) {
                int tries = first == second ? 1 : SWITCH_TICKS.length;
                for (int i = 0; i < tries; i++) {
                    State state = start.copy();
                    int ticks = this.simulate(
                            state, first, second, first == second ? WALK_HORIZON : SWITCH_TICKS[i], WALK_HORIZON);
                    double score = ticks * 5 + this.progress(state) - startProgress;
                    score -= 0.8 * Math.max(0, Math.abs(this.lateral(state.x, state.z) - this.lane) - LANE_TOLERANCE);
                    if (first != second) score -= 0.03;
                    if (current != null && !first.sameDirection(current)) {
                        score -= 0.15;
                        if (heldTicks < MIN_HOLD_TICKS) score -= 3;
                    }
                    if (score > bestScore) {
                        bestScore = score;
                        best = first;
                        bestTicks = ticks;
                    }
                }
            }
        }
        return new Plan(best, bestTicks, bestTicks == WALK_HORIZON);
    }

    /** Starts tapping a repeating rhythm, see {@link #tap}. */
    public void setRhythm(Beat... beats) {
        this.beats = beats;
        this.beatTicks = 0;
        this.timing = new double[beats.length];
        for (int i = 0; i < beats.length; i++) this.timing[i] = randomTiming(beats[i]);
    }

    private static double randomTiming(Beat beat) {
        return beat.typical + (Math.random() - 0.5) * 1.2;
    }

    /**
     * The next tick of the rhythm. How long each beat lasts varies a bit by itself and is stretched or shortened to stay
     * on the bridge. Null when no timing works, then the rhythm starts over.
     */
    public Keys tap(State start) {
        this.placing = true;
        double bestScore = Double.NEGATIVE_INFINITY;
        int best = this.beat;
        if (this.beatTicks == 0) {
            for (int i = 0; i < this.beats.length; i++) {
                double score = this.bestLength(start, i, 0, 0);
                if (this.beats[i].min > 0 && score > bestScore) {
                    bestScore = score;
                    best = i;
                }
            }
        } else {
            Beat current = this.beats[this.beat];
            for (int more = Math.max(1, current.min - this.beatTicks); more <= current.max - this.beatTicks; more++) {
                double penalty = this.timingPenalty(this.beat, this.beatTicks + more);
                double score = this.tapAhead(start.copy(), this.beat, more, 0, penalty);
                if (score > bestScore) {
                    bestScore = score;
                    best = this.beat;
                }
            }
            if (this.beatTicks >= current.min) {
                double penalty = this.timingPenalty(this.beat, this.beatTicks);
                for (int next = this.beat + 1; ; next++) {
                    int index = next % this.beats.length;
                    double score = this.bestLength(start, index, 0, penalty);
                    if (score > bestScore) {
                        bestScore = score;
                        best = index;
                    }
                    if (this.beats[index].min > 0) break;
                }
            }
        }
        if (bestScore < RHYTHM_HORIZON * 5 - FELL_PENALTY / 2) {
            this.beatTicks = 0;
            return null;
        }
        if (best != this.beat || this.beatTicks == 0) {
            this.beat = best;
            this.beatTicks = 0;
            this.timing[best] = randomTiming(this.beats[best]);
        }
        this.beatTicks++;
        return this.beats[best].keys;
    }

    /** Lets the rhythm pick its beat again, e.g. after a jump. */
    public void restartRhythm() {
        this.beatTicks = 0;
    }

    private double timingPenalty(int beat, int ticks) {
        return TIMING_PENALTY * Math.abs(ticks - this.timing[beat]);
    }

    private double bestLength(State start, int beat, int tick, double penalty) {
        double best = Double.NEGATIVE_INFINITY;
        for (int ticks = Math.max(1, this.beats[beat].min); ticks <= this.beats[beat].max; ticks++)
            best = Math.max(
                    best, this.tapAhead(start.copy(), beat, ticks, tick, penalty + this.timingPenalty(beat, ticks)));
        return best;
    }

    /** Score of holding a beat for {@code ticks} and then the best possible continuation. */
    private double tapAhead(State state, int beat, int ticks, int tick, double penalty) {
        Keys keys = this.beats[beat].keys;
        for (; ticks > 0; ticks--) {
            this.move(state, keys.forward, keys.strafe, false);
            this.place(state);
            tick++;
            if (state.y < this.level + 1 - 0.01) return tick * 5 - penalty - FELL_PENALTY;
            double swing = Math.abs(this.lateral(state.x, state.z) - this.lane);
            penalty += Math.max(0, swing - MAX_SWING) * 8;
            if (tick >= RHYTHM_HORIZON) return RHYTHM_HORIZON * 5 - penalty - 0.3 * swing;
        }
        int next = (beat + 1) % this.beats.length;
        double best = this.bestLength(state, next, tick, penalty);
        if (this.beats[next].min == 0)
            best = Math.max(
                    best,
                    this.bestLength(
                            state, (next + 1) % this.beats.length, tick, penalty + this.timingPenalty(next, 0)));
        return best;
    }

    /**
     * Before the first block: which keys to press so that the steps line up with the blocks once the bridge starts. That's
     * {@code keys}, unless pressing one of {@code corrections} for a few ticks first gives a longer run.
     */
    public Keys planStart(State start, Keys keys, Keys[] corrections, float[] pitches) {
        this.placing = true;
        Keys best = keys;
        double bestScore = this.bestRun(start, keys, pitches) - this.offCenter(start, keys);
        for (Keys correction : corrections) {
            State state = start.copy();
            for (int ticks = 1; ticks <= MAX_START_TICKS && bestScore < START_HORIZON; ticks++) {
                this.move(state, correction.forward, correction.strafe, false);
                this.place(state);
                if (state.y < this.level + 1 - 0.01) break;
                // Too close to the edge to change anything.
                if (ticks == 1 && this.simulate(state.copy(), keys, keys, 0, SAFE_TICKS) < SAFE_TICKS) break;
                double score = this.bestRun(state, keys, pitches) - ticks - this.offCenter(state, keys);
                if (score > bestScore) {
                    bestScore = score;
                    best = correction;
                }
            }
        }
        return best;
    }

    /** Penalty for ending up sideways of the lane, once the last key press has worn off. */
    private double offCenter(State start, Keys keys) {
        State state = start.copy();
        this.simulate(state, keys, keys, 0, 4);
        return 100 * Math.max(0, Math.abs(this.lateral(state.x, state.z) - this.lane) - 2 * LANE_TOLERANCE);
    }

    /** Degrees to add to the yaw to drift back to the middle of the lane without touching a key. */
    public float centerYaw(State state) {
        double error = this.lane - this.lateral(state.x, state.z);
        int side = this.directionX != 0 ? this.directionX : -this.directionZ;
        return (float) MathHelper.clamp(error * side * 8, -MAX_CENTER_YAW, MAX_CENTER_YAW);
    }

    /** Whether a bridge that holds {@code keys} keeps going just as long after turning to {@code yaw}. */
    public boolean canTurn(State state, Keys keys, float yaw) {
        if (!state.onGround) return false;
        this.placing = true;
        float before = this.yaw;
        int now = this.simulate(state.copy(), keys, keys, 0, JUMP_CHECK_TICKS);
        this.yaw = yaw;
        int turned = this.simulate(state.copy(), keys, keys, 0, JUMP_CHECK_TICKS);
        this.yaw = before;
        return turned >= now;
    }

    private int bestRun(State start, Keys keys, float[] pitches) {
        float before = this.pitch;
        int best = 0;
        for (float pitch : pitches) {
            this.pitch = pitch;
            best = Math.max(best, this.simulate(start.copy(), keys, keys, 0, START_HORIZON));
            if (best == START_HORIZON) break;
        }
        this.pitch = before;
        return best;
    }

    /**
     * Holds {@code keys} without ever letting go: jumps after about {@code wantedBlocks}, sooner if it has to, at a moment
     * that leaves a good run-up after landing. {@code pitches} are the angles it may aim at.
     */
    public JumpPlan planJump(State start, Keys keys, float[] pitches, double blocksSinceJump, double wantedBlocks) {
        this.placing = true;
        float pitch = this.pitch;
        int level = this.level;
        boolean due = blocksSinceJump >= wantedBlocks;
        boolean holds = this.simulate(start.copy(), keys, keys, 0, JUMP_CHECK_TICKS) == JUMP_CHECK_TICKS;
        if (holds && !due) return new JumpPlan(pitch, false);

        float bestPitch = pitch;
        boolean bestJump = false;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (float before : pitches) {
            double turn = 2 * Math.abs(before - pitch);
            this.pitch = before;
            if (!holds) {
                double score = this.simulate(start.copy(), keys, keys, 0, AFTER_JUMP_TICKS)
                        - (due ? AFTER_JUMP_TICKS : 0)
                        - turn;
                if (score > bestScore) {
                    bestScore = score;
                    bestPitch = before;
                    bestJump = false;
                }
            }
            for (int wait = 0; wait <= MAX_JUMP_WAIT; wait++) {
                State landed = start.copy();
                this.pitch = before;
                if (!this.jumpAndLand(landed, keys, wait)) continue;
                this.level = level + 1;
                double run = Double.NEGATIVE_INFINITY;
                for (float after : pitches) {
                    this.pitch = after;
                    run = Math.max(
                            run,
                            this.simulate(landed.copy(), keys, keys, 0, AFTER_JUMP_TICKS)
                                    - 2 * Math.abs(after - before));
                }
                this.level = level;
                if (run < MIN_LANDED_TICKS) continue;
                double early = Math.max(0, wantedBlocks - blocksSinceJump - wait * this.speed * 2.2);
                double score = run - 4 * early - turn - 1.5 * wait;
                if (score > bestScore) {
                    bestScore = score;
                    bestPitch = before;
                    bestJump = wait == 0;
                }
            }
        }
        this.pitch = pitch;
        return new JumpPlan(bestPitch, bestJump);
    }

    /**
     * In the air, or jumping now ({@code jump}): keys out of {@code options}, switched once at most, and one of
     * {@code pitches} that keep placing blocks and land back on the bridge. Changes keys and pitch as little as possible.
     */
    public AirPlan planAir(State start, List<Keys> options, float[] pitches, Keys current, boolean jump) {
        this.placing = true;
        float pitch = this.pitch;
        int level = this.level;
        double startProgress = this.progress(start);
        double bestScore = Double.NEGATIVE_INFINITY;
        Keys bestKeys = options.get(0);
        float bestPitch = pitch;
        int bestTicks = 0;
        for (float aim : pitches) {
            double turn = 2 * Math.abs(aim - pitch);
            for (Keys first : options) {
                for (Keys second : options) {
                    int tries = first == second ? 1 : SWITCH_TICKS.length;
                    for (int i = 0; i < tries; i++) {
                        this.pitch = aim;
                        State state = start.copy();
                        int ticks =
                                this.fly(state, first, second, first == second ? AIR_HORIZON : SWITCH_TICKS[i], jump);
                        this.level = level;
                        double score = ticks * 5 + this.progress(state) - startProgress - turn;
                        score -= 0.8
                                * Math.max(0, Math.abs(this.lateral(state.x, state.z) - this.lane) - LANE_TOLERANCE);
                        if (first != second) score -= 0.03;
                        if (current != null && !first.sameDirection(current)) score -= 0.15;
                        if (score > bestScore) {
                            bestScore = score;
                            bestKeys = first;
                            bestPitch = aim;
                            bestTicks = ticks;
                        }
                    }
                }
            }
        }
        this.pitch = pitch;
        return new AirPlan(bestKeys, bestPitch, bestTicks == AIR_HORIZON);
    }

    /** Ticks a jump stays on the bridge, {@link #AIR_HORIZON} once it has stood on it for a while after landing. */
    private int fly(State state, Keys first, Keys second, int switchAt, boolean jump) {
        int landed = -1;
        for (int tick = 0; tick < AIR_HORIZON; tick++) {
            Keys keys = tick < switchAt ? first : second;
            this.move(state, keys.forward, keys.strafe, jump && tick == 0);
            // Landed on a block placed on top of the bridge.
            if (state.onGround && state.y > this.level + 1.9) this.level++;
            this.place(state);
            if (state.y < this.level + 1 - 0.01) return tick;
            if (!state.onGround) continue;
            if (landed < 0) landed = tick;
            if (tick - landed >= LANDED_TICKS) break;
        }
        return AIR_HORIZON;
    }

    /** Jumps after {@code wait} ticks and stops on the block placed on top of the bridge. False if that fails. */
    private boolean jumpAndLand(State state, Keys keys, int wait) {
        for (int tick = 0; tick < wait + JUMP_TICKS; tick++) {
            this.move(state, keys.forward, keys.strafe, tick == wait);
            if (state.onGround && state.y > this.level + 1.9) {
                this.level++;
                this.place(state);
                this.level--;
                return true;
            }
            this.place(state);
            if (state.y < this.level + 1 - 0.01) return false;
        }
        return false;
    }

    private int simulate(State state, Keys first, Keys second, int switchAt, int horizon) {
        for (int tick = 0; tick < horizon; tick++) {
            Keys keys = tick < switchAt ? first : second;
            this.move(state, keys.forward, keys.strafe, false);
            if (this.placing) this.place(state);
            if (state.y < this.level + 1 - 0.01) return tick;
        }
        return horizon;
    }

    private boolean isSolid(State state, int x, int y, int z) {
        return state.hasPlaced(x, y, z) || this.world.isSolid(x, y, z);
    }

    private float friction(State state) {
        if (!state.onGround) return 0.91F;
        int x = MathHelper.floor(state.x), y = MathHelper.floor(state.y) - 1, z = MathHelper.floor(state.z);
        return (state.hasPlaced(x, y, z) ? 0.6F : this.world.slipperiness(x, y, z)) * 0.91F;
    }

    private void move(State state, float forward, float strafe, boolean jump) {
        if (state.jumpTicks > 0) state.jumpTicks--;
        if (Math.abs(state.velocityX) < 0.005) state.velocityX = 0;
        if (Math.abs(state.velocityY) < 0.005) state.velocityY = 0;
        if (Math.abs(state.velocityZ) < 0.005) state.velocityZ = 0;
        if (!jump) {
            state.jumpTicks = 0;
        } else if (state.onGround && state.jumpTicks == 0) {
            state.velocityY = this.jumpVelocity;
            state.jumpTicks = 10;
        }

        forward *= 0.98F;
        strafe *= 0.98F;
        float friction = this.friction(state);
        float length = forward * forward + strafe * strafe;
        if (length >= 1.0E-4F) {
            float acceleration = state.onGround ? this.speed * 0.16277136F / (friction * friction * friction) : 0.02F;
            float scale = acceleration / Math.max(1.0F, MathHelper.sqrt(length));
            float sin = MathHelper.sin(this.yaw * (float) Math.PI / 180.0F);
            float cos = MathHelper.cos(this.yaw * (float) Math.PI / 180.0F);
            state.velocityX += (strafe * cos - forward * sin) * scale;
            state.velocityZ += (forward * cos + strafe * sin) * scale;
        }

        double moveY = state.velocityY < 0 ? this.clipFall(state) : state.velocityY;
        boolean landed = moveY != state.velocityY;
        state.onGround = landed;
        state.y += moveY;
        if (landed) state.velocityY = 0;
        state.x += state.velocityX;
        state.z += state.velocityZ;

        // Vanilla uses the friction from before the move: a jump still gets the ground's, a landing the air's.
        state.velocityY = (state.velocityY - 0.08) * 0.98F;
        state.velocityX *= friction;
        state.velocityZ *= friction;
    }

    private double clipFall(State state) {
        double moveY = state.velocityY;
        int maxX = MathHelper.floor(state.x + HALF_WIDTH - EPSILON);
        int maxZ = MathHelper.floor(state.z + HALF_WIDTH - EPSILON);
        int minY = MathHelper.floor(state.y + moveY);
        for (int y = MathHelper.floor(state.y + EPSILON) - 1; y >= minY; y--)
            for (int x = MathHelper.floor(state.x - HALF_WIDTH + EPSILON); x <= maxX; x++)
                for (int z = MathHelper.floor(state.z - HALF_WIDTH + EPSILON); z <= maxZ; z++)
                    if (this.isSolid(state, x, y, z)) return Math.max(moveY, Math.min(0, y + 1 - state.y));
        return moveY;
    }

    /** Right clicks: places against the block under the crosshair if that extends the bridge. */
    private void place(State state) {
        double yawRadians = Math.toRadians(this.yaw), pitchRadians = Math.toRadians(this.pitch);
        double lookX = -Math.sin(yawRadians) * Math.cos(pitchRadians);
        double lookY = -Math.sin(pitchRadians);
        double lookZ = Math.cos(yawRadians) * Math.cos(pitchRadians);
        double eyeY = state.y + EYE_HEIGHT;
        int x = MathHelper.floor(state.x), y = MathHelper.floor(eyeY), z = MathHelper.floor(state.z);
        int stepX = lookX > 0 ? 1 : -1, stepY = lookY > 0 ? 1 : -1, stepZ = lookZ > 0 ? 1 : -1;
        double deltaX = Math.abs(1 / lookX), deltaY = Math.abs(1 / lookY), deltaZ = Math.abs(1 / lookZ);
        double nextX = Math.abs(x + (stepX > 0 ? 1 : 0) - state.x) * deltaX;
        double nextY = Math.abs(y + (stepY > 0 ? 1 : 0) - eyeY) * deltaY;
        double nextZ = Math.abs(z + (stepZ > 0 ? 1 : 0) - state.z) * deltaZ;
        while (true) {
            int faceX = 0, faceY = 0, faceZ = 0;
            double distance;
            if (nextY <= nextX && nextY <= nextZ) {
                distance = nextY;
                nextY += deltaY;
                y += stepY;
                faceY = -stepY;
            } else if (nextX <= nextZ) {
                distance = nextX;
                nextX += deltaX;
                x += stepX;
                faceX = -stepX;
            } else {
                distance = nextZ;
                nextZ += deltaZ;
                z += stepZ;
                faceZ = -stepZ;
            }
            if (distance > this.reach) return;
            if (!this.isSolid(state, x, y, z)) continue;
            double height = eyeY + lookY * distance - y;
            if (faceY == 0 && (height < AIM_MARGIN || height > 1 - AIM_MARGIN)) return;
            if (this.extendsBridge(state, y, faceX, faceY, faceZ)
                    && !this.isSolid(state, x + faceX, y + faceY, z + faceZ)
                    && !intersects(state, x + faceX, y + faceY, z + faceZ))
                state.place(x + faceX, y + faceY, z + faceZ);
            return;
        }
    }

    /** Whether a click on this face of a block at height {@code y} builds the bridge further. */
    public boolean extendsBridge(State state, int y, int faceX, int faceY, int faceZ) {
        // Mid-jump the block goes on top of the last one, which raises the bridge.
        if (faceY != 0) return faceY > 0 && !state.onGround && y == this.level && state.y >= y + 2;
        if (y != this.level && (state.onGround || y != this.level + 1)) return false;
        return faceX * this.directionX + faceZ * this.directionZ > 0;
    }

    private static boolean intersects(State state, int x, int y, int z) {
        return x < state.x + HALF_WIDTH
                && x + 1 > state.x - HALF_WIDTH
                && z < state.z + HALF_WIDTH
                && z + 1 > state.z - HALF_WIDTH
                && y < state.y + 1.8
                && y + 1 > state.y + EPSILON;
    }
}
