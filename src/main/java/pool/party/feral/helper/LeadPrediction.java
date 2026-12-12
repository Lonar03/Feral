package pool.party.feral.helper;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Queue;
import java.util.function.DoubleFunction;
import net.minecraft.entity.Entity;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.EntityMoveS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityTeleportS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityVelocityS2CPacket;
import net.minecraft.network.packet.s2c.play.RemoveEntitiesS2CPacket;
import net.minecraft.world.World;
import pool.party.feral.mixin.impl.accessor.IAccessorS14PacketEntity;

public final class LeadPrediction {
    private LeadPrediction() {}

    public static final class TargetPrediction {
        private final double x;
        private final double y;
        private final double z;
        private final double positionUncertainty;
        private final double confidence;
        private final String profileName;
        private final String movementLabel;
        private final boolean terrainPath;

        public TargetPrediction(
                double x,
                double y,
                double z,
                double positionUncertainty,
                double confidence,
                String profileName,
                String movementLabel) {
            this(x, y, z, positionUncertainty, confidence, profileName, movementLabel, false);
        }

        public TargetPrediction(
                double x,
                double y,
                double z,
                double positionUncertainty,
                double confidence,
                String profileName,
                String movementLabel,
                boolean terrainPath) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.positionUncertainty = positionUncertainty;
            this.confidence = confidence;
            this.profileName = profileName;
            this.movementLabel = movementLabel;
            this.terrainPath = terrainPath;
        }

        public double getX() {
            return this.x;
        }

        public double getY() {
            return this.y;
        }

        public double getZ() {
            return this.z;
        }

        public double getPositionUncertainty() {
            return this.positionUncertainty;
        }

        public double getConfidence() {
            return this.confidence;
        }

        public String getProfileName() {
            return this.profileName;
        }

        public String getMovementLabel() {
            return this.movementLabel;
        }

        public boolean hasTerrainPath() {
            return this.terrainPath;
        }
    }

    public static final class EntityPositionTracker {
        private static final double NANOS_PER_TICK = 5.0E7;
        private final Object stateLock = new Object();
        private final Map<Integer, PositionState> stateByEntityId = new HashMap<>();
        private final Queue<PendingUpdate> pendingUpdates = new ArrayDeque<>();
        private final Queue<Integer> removedEntityIds = new ArrayDeque<>();

        public void clear() {
            synchronized (this.stateLock) {
                this.stateByEntityId.clear();
                this.pendingUpdates.clear();
                this.removedEntityIds.clear();
            }
        }

        void onPacketReceived(Packet<?> var1, World var2, boolean trackGroundTransitions) {
            double var3 = System.nanoTime() / NANOS_PER_TICK;
            synchronized (this.stateLock) {
                if (var1 instanceof RemoveEntitiesS2CPacket) {
                    for (int var9 : ((RemoveEntitiesS2CPacket) var1).getIds()) {
                        this.stateByEntityId.remove(var9);
                        this.dropQueuedUpdates(var9);
                        this.removedEntityIds.add(var9);
                    }
                } else if (var1 instanceof EntityMoveS2CPacket) {
                    EntityMoveS2CPacket var12 = (EntityMoveS2CPacket) var1;
                    int var15 = ((IAccessorS14PacketEntity) var12).getEntityId();
                    PositionState var17 = this.stateByEntityId.get(var15);
                    if (var17 == null) {
                        Entity var19 = var2 == null ? null : var2.getEntity(var15);
                        if (var19 == null) {
                            return;
                        }

                        var17 = new PositionState(
                                var19.lastKnownX / 32.0, var19.lastKnownY / 32.0, var19.lastKnownZ / 32.0);
                        this.stateByEntityId.put(var15, var17);
                    }

                    var17.x = var17.x + (double) var12.getDx() / 32.0;
                    var17.y = var17.y + (double) var12.getDy() / 32.0;
                    var17.z = var17.z + (double) var12.getDz() / 32.0;
                    var17.grounded = var12.getOnGround();
                    var17.time = var3;
                    this.pendingUpdates.add(new PendingUpdate(var15, var3, var17.x, var17.y, var17.z, false, false));
                } else if (var1 instanceof EntityTeleportS2CPacket) {
                    EntityTeleportS2CPacket packet = (EntityTeleportS2CPacket) var1;
                    int id = packet.getId();
                    PositionState next =
                            new PositionState(packet.getX() / 32.0, packet.getY() / 32.0, packet.getZ() / 32.0);
                    next.grounded = packet.getOnGround();
                    next.time = var3;
                    PositionState previous = this.stateByEntityId.put(id, next);
                    // Vanilla also sends absolute positions at takeoff and landing.
                    boolean continuous = trackGroundTransitions && next.isGroundTransitionFrom(previous);
                    this.pendingUpdates.add(new PendingUpdate(id, var3, next.x, next.y, next.z, !continuous, false));
                } else if (var1 instanceof EntityVelocityS2CPacket) {
                    EntityVelocityS2CPacket var14 = (EntityVelocityS2CPacket) var1;
                    this.pendingUpdates.add(new PendingUpdate(
                            var14.getId(),
                            var3,
                            var14.getVelocityX() / 8000.0,
                            var14.getVelocityY() / 8000.0,
                            var14.getVelocityZ() / 8000.0,
                            false,
                            true));
                }
            }
        }

        public void trackInitialPosition(int var1, double var2, double var4, double var6) {
            synchronized (this.stateLock) {
                if (!this.stateByEntityId.containsKey(var1)) {
                    this.stateByEntityId.put(var1, new PositionState(var2, var4, var6));
                    this.pendingUpdates.add(new PendingUpdate(
                            var1, System.nanoTime() / NANOS_PER_TICK, var2, var4, var6, false, false));
                }
            }
        }

        public void forceSample(int var1, double var2, double var4, double var6) {
            synchronized (this.stateLock) {
                this.stateByEntityId.put(var1, new PositionState(var2, var4, var6));
                this.pendingUpdates.add(
                        new PendingUpdate(var1, System.nanoTime() / NANOS_PER_TICK, var2, var4, var6, true, false));
            }
        }

        public void removeEntity(int var1) {
            synchronized (this.stateLock) {
                this.stateByEntityId.remove(var1);
                this.dropQueuedUpdates(var1);
            }
        }

        public int[] pollRemovedEntityIds() {
            synchronized (this.stateLock) {
                int[] var2 = new int[this.removedEntityIds.size()];
                int var3 = 0;

                Integer var4;
                while ((var4 = this.removedEntityIds.poll()) != null) {
                    var2[var3++] = var4;
                }

                return var2;
            }
        }

        public boolean hasPendingTeleport(int var1) {
            synchronized (this.stateLock) {
                for (PendingUpdate var4 : this.pendingUpdates) {
                    if (var4.entityId == var1 && var4.teleported) {
                        return true;
                    }
                }

                return false;
            }
        }

        private void dropQueuedUpdates(int var1) {
            Iterator var2 = this.pendingUpdates.iterator();

            while (var2.hasNext()) {
                if (((PendingUpdate) var2.next()).entityId == var1) {
                    var2.remove();
                }
            }
        }

        public void flushToPredictor(MotionPredictor var1) {
            synchronized (this.stateLock) {
                PendingUpdate var3;
                while ((var3 = this.pendingUpdates.poll()) != null) {
                    if (var3.isVelocityPacket) {
                        var1.applyVelocityPacket(var3.entityId, var3.time, var3.x, var3.y, var3.z);
                    } else {
                        var1.addSample(var3.entityId, var3.time, var3.x, var3.y, var3.z, var3.teleported);
                    }
                }
            }
        }

        private static final class PendingUpdate {
            public final int entityId;
            public final double time;
            public final double x;
            public final double y;
            public final double z;
            public final boolean teleported;
            public final boolean isVelocityPacket;

            PendingUpdate(
                    int entityId,
                    double time,
                    double x,
                    double y,
                    double z,
                    boolean teleported,
                    boolean isVelocityPacket) {
                this.entityId = entityId;
                this.time = time;
                this.x = x;
                this.y = y;
                this.z = z;
                this.teleported = teleported;
                this.isVelocityPacket = isVelocityPacket;
            }
        }

        private static final class PositionState {
            public double x;
            public double y;
            public double z;
            double time = Double.NEGATIVE_INFINITY;
            boolean grounded;

            PositionState(double x, double y, double z) {
                this.x = x;
                this.y = y;
                this.z = z;
            }

            boolean isGroundTransitionFrom(PositionState previous) {
                if (previous == null || this.grounded == previous.grounded || this.time - previous.time > 4)
                    return false;
                double dx = this.x - previous.x, dz = this.z - previous.z;
                return dx * dx + dz * dz < 1 && Math.abs(this.y - previous.y) < (this.grounded ? 2 : 1.65);
            }
        }
    }

    public static final class MotionPredictor {
        private static final int MAX_SAMPLES = 20;
        private static final double MAX_POSITION_JUMP_DISTANCE = 64.0;
        private static final double MAX_ACCELERATION = 0.12;
        private static final double MAX_UPWARD_VELOCITY = 0.82;
        private static final double MIN_DOWNWARD_VELOCITY = 1.5;
        private static final double VELOCITY_PACKET_WINDOW_TICKS = 3.5;
        private static final int STALE_VELOCITY_TICKS = 3;
        private static final double COLLISION_EPSILON = 0.001;
        private static final double VERTICAL_DRAG = 0.98;
        private static final double GRAVITY = 0.08;
        private static final double TERMINAL_VELOCITY = -GRAVITY * VERTICAL_DRAG / (1 - VERTICAL_DRAG);
        // A 10-tick Bridge Assist delay plus approach time can span most of this window.
        private static final int BRIDGE_HISTORY_TICKS = 24;
        private static final int BRIDGE_PAUSE_TICKS = 12;
        private static final String[] MOVEMENT_LABELS =
                new String[] {"velocity", "acceleration", "turn", "airborne", "stationary"};
        private final Map<Integer, TrackedEntity> trackedEntities = new HashMap<>();
        private final Deque<Sample> recentSupports = new ArrayDeque<>();
        private final boolean terrainAware;
        private double currentTime = Double.NaN;

        public MotionPredictor() {
            this(false);
        }

        /** Enables the newer terrain and impulse model without changing existing callers. */
        public MotionPredictor(boolean terrainAware) {
            this.terrainAware = terrainAware;
        }

        public synchronized void setCurrentTime(double var1) {
            this.currentTime = var1;
        }

        public synchronized void resetAll() {
            this.trackedEntities.clear();
            this.recentSupports.clear();
        }

        synchronized void recordSupport(double time, double x, double y, double z) {
            while (!this.recentSupports.isEmpty()
                    && (this.recentSupports.size() >= 128
                            || time - this.recentSupports.getFirst().time > BRIDGE_HISTORY_TICKS)) {
                this.recentSupports.removeFirst();
            }
            this.recentSupports.addLast(new Sample(time, x, y, z));
        }

        public synchronized void removeEntity(int var1) {
            this.trackedEntities.remove(var1);
        }

        public synchronized boolean hasSamples(int var1) {
            TrackedEntity var2 = this.trackedEntities.get(var1);
            return var2 != null && !var2.samples.isEmpty();
        }

        public synchronized double computeSquaredDistanceToLastSample(int var1, double var2, double var4, double var6) {
            TrackedEntity var8 = this.trackedEntities.get(var1);
            Sample var9 = var8 == null ? null : var8.samples.peekLast();
            return var9 == null
                    ? Double.MAX_VALUE
                    : square(var9.posX - var2) + square(var9.posY - var4) + square(var9.posZ - var6);
        }

        public synchronized boolean hasRecentVelocity(int var1) {
            TrackedEntity var2 = this.trackedEntities.get(var1);
            return var2 != null && this.hasRecentVelocityPacket(var2);
        }

        public synchronized boolean hasObservedAirborne(int id) {
            TrackedEntity tracked = this.trackedEntities.get(id);
            if (tracked == null || tracked.onGround || tracked.samples.size() < 2 || Double.isNaN(this.currentTime))
                return false;
            Sample[] samples = tracked.samples.toArray(new Sample[tracked.samples.size()]);
            Sample last = samples[samples.length - 1], previous = samples[samples.length - 2];
            double dt = last.time - previous.time;
            return dt > 0.0
                    && dt <= 2.0
                    && this.currentTime >= last.time
                    && this.currentTime - last.time <= 2.0
                    && Math.abs(last.posY - previous.posY) / dt > 0.025;
        }

        public synchronized void addSample(
                int var1, double var2, double var4, double var6, double var8, boolean var10) {
            TrackedEntity var11 = this.trackedEntities.get(var1);
            if (var11 == null) {
                var11 = new TrackedEntity();
                this.trackedEntities.put(var1, var11);
            }

            boolean var12 = this.hasRecentVelocityPacket(var11);
            if (!this.terrainAware && var12 && var11.hintTickCount == 0) {
                var11.samples.clear();
                this.resetCandidateWeights(var11);
            }

            Sample var13 = var11.samples.peekLast();
            double var14 = var13 == null
                    ? 0.0
                    : square(var4 - var13.posX) + square(var6 - var13.posY) + square(var8 - var13.posZ);
            if (!var10 && !(var14 > MAX_POSITION_JUMP_DISTANCE) && (var13 == null || !(var2 <= var13.time))) {
                if (var13 != null && var11.samples.size() >= 3) {
                    this.updateCandidateWeights(var11, var13, var2, var4, var6, var8);
                }
            } else {
                var11.samples.clear();
                this.resetTrackedMotion(var11);
            }

            var11.samples.addLast(new Sample(var2, var4, var6, var8));
            this.resetPathCache(var11);
            if (this.terrainAware
                    && var11.impulseEvidence >= 0
                    && var2 > var11.lastVelocitySampleTime
                    && var13 != null
                    && var13.time >= var11.lastVelocitySampleTime
                    && var2 > var13.time) {
                var11.impulseEvidence++;
            }
            if (var12) {
                var11.hintTickCount++;
                if (!this.terrainAware && var11.hintTickCount >= STALE_VELOCITY_TICKS) {
                    this.clearVelocityPacketState(var11);
                }
            } else if (!this.terrainAware
                    || !Double.isNaN(this.currentTime)
                            && this.currentTime - var11.lastVelocitySampleTime > VELOCITY_PACKET_WINDOW_TICKS) {
                this.clearVelocityPacketState(var11);
            }

            while (var11.samples.size() > MAX_SAMPLES) {
                var11.samples.removeFirst();
            }
        }

        public synchronized void applyVelocityPacket(int var1, double var2, double var4, double var6, double var8) {
            TrackedEntity var10 = this.trackedEntities.get(var1);
            if (var10 == null) {
                var10 = new TrackedEntity();
                this.trackedEntities.put(var1, var10);
            }

            var10.hintVelocityX = var4;
            var10.hintVelocityY = var6;
            var10.hintVelocityZ = var8;
            var10.lastVelocitySampleTime = var2;
            var10.hasMovementHint = true;
            var10.hintTickCount = 0;
            this.resetPathCache(var10);

            if (this.terrainAware) {
                var10.impulseEvidence = 0;
                this.resetCandidateWeights(var10);
                return;
            }
            for (int var11 = 0; var11 < var10.candidateWeights.length - 1; var11++) {
                var10.candidateWeights[var11] = Math.max(var10.candidateWeights[var11], 0.45);
            }

            var10.candidateWeights[4] = Math.max(var10.candidateWeights[4], 0.18);
        }

        public synchronized void updateMotionStateInternal(
                int var1, float var2, boolean var3, boolean var4, boolean var5, int var6, boolean var7) {
            this.updateMotionStateInternal(var1, var2, var3, var4, var5, var6, var7, false, false, false);
        }

        public synchronized void updateMotionStateInternal(
                int var1,
                float var2,
                boolean var3,
                boolean var4,
                boolean var5,
                int var6,
                boolean var7,
                boolean sneaking,
                boolean bridgePose,
                boolean freeAir) {
            TrackedEntity var8 = this.trackedEntities.get(var1);
            if (var8 == null) {
                var8 = new TrackedEntity();
                this.trackedEntities.put(var1, var8);
            }

            if (var8.hasInputState && var8.usingItem != var3) {
                if (this.terrainAware) this.resetCandidateWeights(var8);
                else this.resetTrackedMotion(var8);
                this.resetPathCache(var8);
            } else if (var8.hasInputState
                    && (var8.placingBlockDown != var7
                            || this.terrainAware
                                    && (var8.sneaking != sneaking
                                            || var8.onGround != var5
                                            || var8.jumpBoostAmplifier != var6
                                            || var8.bridgePose != bridgePose
                                            || var8.freeAir != freeAir))) {
                this.resetPathCache(var8);
            }

            if (!bridgePose) {
                var8.clearBridgeSneak();
            } else if (var5) {
                var8.bridgeGround = var8.samples.peekLast();
                if (sneaking) var8.bridgeSneakTime = this.currentTime;
            }
            var8.inputYaw = var2;
            var8.usingItem = var3;
            var8.sprinting = var4;
            var8.onGround = var5;
            var8.placingBlockDown = var7;
            var8.sneaking = sneaking;
            var8.bridgePose = bridgePose;
            var8.freeAir = freeAir;
            var8.jumpBoostAmplifier = var6;
            var8.hasInputState = true;
        }

        public synchronized TargetPrediction predict(int var1, double var2, CollisionCheck var4) {
            return this.forecast(var1, var4, false).apply(var2);
        }

        public synchronized TargetPrediction predictBow(int id, double ticks, CollisionCheck collision) {
            return this.forecast(id, collision, this.terrainAware).apply(ticks);
        }

        /** Reuse one motion fit for all horizons in a synchronous solve. */
        synchronized DoubleFunction<TargetPrediction> forecast(int id, CollisionCheck collision, boolean bow) {
            return this.forecast(id, collision, bow, false);
        }

        synchronized DoubleFunction<TargetPrediction> forecast(
                int id, CollisionCheck collision, boolean bow, boolean loft) {
            TrackedEntity tracked = this.trackedEntities.get(id);
            if (tracked == null || tracked.samples.isEmpty()) return ticks -> null;

            MotionModel model = this.buildMotionModel(tracked);
            this.updateAirborneWeights(tracked, model);
            AirFit air = bow && collision != null ? this.observedAir(tracked, model) : null;
            if (air != null) {
                model.implausible = false;
                model.velocityY = air.velocityY;
                model.velocityX = air.velocityX;
                model.velocityZ = air.velocityZ;
                model.falling = true;
            }
            if (loft && air == null) this.fitSteadyGround(tracked, model);
            int index = Double.isNaN(model.groundError) ? this.selectPredictionIndex(tracked, model) : 0;
            return lead -> this.predict(tracked, model, air, index, lead, collision, bow);
        }

        private TargetPrediction predict(
                TrackedEntity tracked,
                MotionModel model,
                AirFit air,
                int index,
                double lead,
                CollisionCheck collision,
                boolean bow) {
            double ticks = Math.min(80, Math.max(0, lead) + model.timeSinceLastSample);
            double[] position = null;
            if (model.implausible) {
                Sample last = model.lastSample;
                position = new double[] {last.posX, last.posY, last.posZ};
            } else if (collision != null && ticks > 0) {
                if (this.terrainAware && (!model.stationary || bow && tracked.bridgePose))
                    position = this.resolveTerrainPosition(tracked, model, index, ticks, collision, bow, air != null);
                if (position == null)
                    position = this.resolveCollisionFreePosition(tracked, model, index, ticks, collision);
            }
            if (position == null) position = this.predictPosition(tracked, model, index, ticks);

            boolean terrain = position.length > 3;
            BridgeFit bridge = terrain ? tracked.terrainPath.bridge : null;
            double terrainUncertainty = terrain ? position[3] : 0;
            double ambiguity = (terrain ? position[4] : 0) + (bridge != null ? terrainUncertainty : 0);
            boolean impulse = this.terrainAware && tracked.impulseEvidence >= 0;
            double error = bridge != null
                    ? 0.045
                    : Math.max(
                            0.015,
                            Double.isNaN(model.groundError) ? tracked.candidateWeights[index] : model.groundError);
            double evidence = clampValue((tracked.samples.size() - 1) / 5.0, 0.18, 1);
            if (model.stationary && bridge == null && !impulse)
                evidence = Math.max(evidence, Math.min(1, 0.58 + model.timeSinceLastSample * 0.1));
            if (impulse) evidence = Math.min(evidence, Math.max(0.18, tracked.impulseEvidence / 5.0));
            double stale = Math.max(0, (bridge == null ? model.timeSinceLastSample : bridge.quietTicks) - 2);
            double stalePenalty = bridge != null ? stale * 0.045 : !model.stationary || impulse ? stale * 0.18 : 0;
            double confidence = clampValue(
                    evidence * Math.exp(-1.9 * error - stalePenalty - ticks * (0.005 + Math.min(0.012, error * 0.009))),
                    0.02,
                    0.99);
            if (model.implausible) confidence = Math.min(confidence, 0.25);
            else if (model.applyingVelocityPacket || model.recentVelocityPacket) confidence = Math.min(confidence, 0.3);
            confidence *= Math.exp(-ambiguity);
            if (air != null && terrain && position[5] != 0 && position[1] >= -64) {
                double airborne =
                        air.confidence * Math.exp(-0.012 * ticks - 0.16 * Math.max(0, model.timeSinceLastSample - 1));
                confidence = Math.max(confidence, airborne);
            }
            double uncertainty = 0.08 + 1.8 * error + ticks * (0.018 + 0.02 * error) + terrainUncertainty;
            return new TargetPrediction(
                    position[0],
                    position[1],
                    position[2],
                    model.implausible ? Math.max(uncertainty, 0.75) : uncertainty,
                    confidence,
                    bridge != null ? "bridge" : MOVEMENT_LABELS[index],
                    bridge != null ? "bridging" : this.describeMotionState(tracked, model),
                    terrain);
        }

        private BridgeFit observedBridge(
                TrackedEntity tracked, MotionModel model, CollisionCheck collision, boolean grounded) {
            if (!tracked.bridgePose
                    || model.implausible
                    || model.recentVelocityPacket
                    || model.timeSinceLastSample > BRIDGE_PAUSE_TICKS
                    || tracked.samples.size() < 4) return null;
            Iterator<Sample> samples = tracked.samples.descendingIterator();
            Sample last = samples.next(), older = last;
            double headingX = 0, headingZ = 0, headingLength = 0, lastProgress = Double.NEGATIVE_INFINITY;
            while (samples.hasNext()) {
                Sample sample = samples.next();
                if (this.currentTime - sample.time > BRIDGE_HISTORY_TICKS) break;
                double dx = older.posX - sample.posX, dz = older.posZ - sample.posZ;
                double distance = Math.hypot(dx, dz);
                if (distance >= 0.03125 && lastProgress == Double.NEGATIVE_INFINITY) lastProgress = older.time;
                if (headingLength >= 0.1
                        && distance >= 0.0625
                        && dx * headingX + dz * headingZ < 0.5 * distance * headingLength) break;
                older = sample;
                if (headingLength < 0.1) {
                    headingX = last.posX - older.posX;
                    headingZ = last.posZ - older.posZ;
                    headingLength = Math.hypot(headingX, headingZ);
                    if (this.currentTime - older.time > BRIDGE_PAUSE_TICKS && headingLength < 0.1) return null;
                }
            }
            double dx = last.posX - older.posX, dz = last.posZ - older.posZ;
            double distance = Math.hypot(dx, dz);
            double ticks = Math.max(last.time, this.currentTime - 1) - older.time;
            double quietTicks = this.currentTime - lastProgress;
            if (ticks < 2 || distance < 0.1 || distance / ticks > 0.65 || quietTicks > BRIDGE_PAUSE_TICKS) return null;
            double ux = dx / distance, uz = dz / distance;
            double pace = distance / ticks;
            boolean onSurface = grounded || tracked.onGround;
            Sample support = onSurface ? last : tracked.bridgeGround;
            // A packet rounds feet down to 1/32 block; the visible box may already be past the lip.
            double rounding = Math.sqrt(2) / 32.0;
            if (support == null
                    || !(bridgeSupported(collision, support.posX, support.posY, support.posZ)
                            || onSurface
                                    && bridgeSupported(
                                            collision,
                                            support.posX - ux * rounding,
                                            support.posY,
                                            support.posZ - uz * rounding))
                    || !hasBridgeEdge(collision, support, ux, uz)) return null;
            if (!onSurface && !(model.falling && hasRisingLanding(collision, last, support, dx / ticks, dz / ticks)))
                return null;

            Sample latest = null;
            Iterator<Sample> placements = this.recentSupports.descendingIterator();
            while (placements.hasNext()) {
                Sample placed = placements.next();
                if (this.currentTime - placed.time > BRIDGE_HISTORY_TICKS) break;
                double x = placed.posX - support.posX, z = placed.posZ - support.posZ;
                double ahead = x * ux + z * uz;
                if (ahead < -3.2
                        || ahead > 1.8
                        || Math.abs(x * uz - z * ux) > 0.85
                        || Math.abs(placed.posY - support.posY) > 2
                        || collision.isPositionClear(placed.posX, placed.posY - 0.51, placed.posZ)) continue;
                if (latest == null) {
                    if (Math.abs(placed.posY - support.posY) <= 1.01 && placed.time >= older.time - 4) latest = placed;
                    continue;
                }
                double run = (latest.posX - placed.posX) * ux + (latest.posZ - placed.posZ) * uz;
                if (run >= 0.6 && placed.time < latest.time) {
                    double grade = clampValue((latest.posY - placed.posY) / run, -1, 1);
                    // On stairs, time spent moving vertically can hide the pace of the placement cycle.
                    double cycle = latest.time - placed.time;
                    if (grade != 0 && cycle >= 3)
                        pace = clampValue(run / cycle, pace * 0.65, Math.min(0.65, pace * 1.7));
                    return new BridgeFit(
                            ux * pace, uz * pace, latest, grade, 0.08 + 0.10 * Math.abs(grade), quietTicks);
                }
            }
            return latest != null && this.currentTime - tracked.bridgeSneakTime <= BRIDGE_PAUSE_TICKS
                    ? new BridgeFit(ux * pace, uz * pace, latest, 0, 0.16, quietTicks)
                    : null;
        }

        private static final class BridgeFit {
            final double vx, vz, grade, risk, quietTicks;
            final Sample anchor;

            BridgeFit(double vx, double vz, Sample anchor, double grade, double risk, double quietTicks) {
                this.vx = vx;
                this.vz = vz;
                this.anchor = anchor;
                this.grade = grade;
                this.risk = risk;
                this.quietTicks = quietTicks;
            }

            double surface(double x, double y, double z, double dt) {
                if (this.grade == 0) return y;
                double run = ((x - this.anchor.posX) * this.vx + (z - this.anchor.posZ) * this.vz)
                        / Math.hypot(this.vx, this.vz);
                double delta = this.anchor.posY + this.grade * Math.max(0, run) - y;
                return y + clampValue(delta, -0.5 * dt, 0.5 * dt);
            }
        }

        private static boolean hasRisingLanding(
                CollisionCheck collision, Sample air, Sample takeoff, double vx, double vz) {
            double rise = air.posY - takeoff.posY;
            if (rise < 0.25 || air.time - takeoff.time > 12) return false;
            double minHeight = takeoff.posY + 0.45, maxHeight = takeoff.posY + 1 + COLLISION_EPSILON;
            // Keep the learned pace during a climb only when there is a higher surface to land on.
            for (int lead = 0; lead <= 4; lead++) {
                double x = air.posX + vx * lead, z = air.posZ + vz * lead;
                if (collision.isPositionClear(x, maxHeight, z) && !collision.isPositionClear(x, minHeight, z))
                    return true;
            }
            return false;
        }

        private static boolean hasBridgeEdge(
                CollisionCheck collision, Sample start, double directionX, double directionZ) {
            double y = start.posY;
            double sideX = -directionZ, sideZ = directionX;
            for (double ahead = 0.65; ahead <= 2.6; ahead += 0.65) {
                double x = start.posX + ahead * directionX, z = start.posZ + ahead * directionZ;
                if (collision.isPositionClear(x, y - COLLISION_EPSILON, z) && collision.isPositionClear(x, y, z))
                    return true;
                // A higher block can hide the edge ahead. Look beside a narrow rising path.
                if (!collision.isPositionClear(x, y, z)
                        && collision.isPositionClear(x, y + 1.01, z)
                        && (collision.isPositionClear(x + sideX, y - 1, z + sideZ)
                                || collision.isPositionClear(x - sideX, y - 1, z - sideZ))) return true;
            }
            return false;
        }

        private static boolean bridgeSupported(CollisionCheck collision, double x, double y, double z) {
            return collision.isPositionClear(x, y, z) && !collision.isPositionClear(x, y - COLLISION_EPSILON, z);
        }

        private double repeatedJumpFloor(TrackedEntity tracked, MotionModel model, CollisionCheck collision) {
            if (!tracked.freeAir
                    || model.recentVelocityPacket
                    || model.timeSinceLastSample > 3
                    || tracked.usingItem
                    || tracked.sneaking) return Double.NaN;
            Sample[] samples = tracked.samples.toArray(new Sample[tracked.samples.size()]);
            for (int i = samples.length - 3; i >= 2; i--) {
                Sample valley = samples[i], older = samples[i - 2], newer = samples[i + 2];
                if (model.lastSample.time - valley.time > 6 + 2 * jumpVelocity(tracked) / GRAVITY) break;
                double below = valley.posY - 0.45;
                if (valley.posY <= Math.min(samples[i - 1].posY, samples[i + 1].posY)
                        && older.posY - valley.posY >= 0.35
                        && newer.posY - valley.posY >= 0.25
                        && newer.time - older.time <= 11
                        && !collision.isPositionClear(valley.posX, below, valley.posZ)
                        && collision.isPositionClear(valley.posX, valley.posY, valley.posZ)) {
                    return clearVerticalBoundary(collision, valley.posX, valley.posZ, valley.posY, below, 8);
                }
            }
            return Double.NaN;
        }

        private AirFit observedAir(TrackedEntity tracked, MotionModel model) {
            if (!tracked.freeAir
                    || tracked.onGround
                    || model.stationary
                    || model.recentVelocityPacket
                    || tracked.impulseEvidence >= 0 && tracked.impulseEvidence < 4
                    || model.timeSinceLastSample > 3.0
                    || tracked.samples.size() < 4) return null;
            if (tracked.airSample != model.lastSample) {
                tracked.airSample = model.lastSample;
                tracked.airFit = this.fitAir(tracked.samples.descendingIterator());
            }
            return tracked.airFit;
        }

        private AirFit fitAir(Iterator<Sample> samples) {
            Sample[] recent = new Sample[4];
            for (int i = recent.length - 1; i >= 0; i--) recent[i] = samples.next();
            int[] intervals = new int[recent.length];
            boolean plausibleTiming = true;
            for (int i = 1; i < recent.length; i++) {
                double elapsed = recent[i].time - recent[i - 1].time;
                intervals[i] = (int) Math.round(elapsed);
                plausibleTiming &= intervals[i] >= 1 && intervals[i] <= 3 && Math.abs(elapsed - intervals[i]) <= 0.45;
            }
            AirFit observed = plausibleTiming ? this.fitAir(recent, intervals) : null;
            if (observed != null || Math.abs(recent[3].time - recent[0].time - 6) > 2) return observed;
            // A regular 2-tick player update can arrive early or late; verify it against the flight path.
            return this.fitAir(recent, new int[] {0, 2, 2, 2});
        }

        private AirFit fitAir(Sample[] recent, int[] intervals) {
            int elapsedTicks = 0;
            double prevVx = 0, prevVz = 0, lateralError = 0, maxVertical = 0;
            for (int i = 1; i < recent.length; i++) {
                Sample a = recent[i - 1], b = recent[i];
                int ticks = intervals[i];
                double vx = (b.posX - a.posX) / ticks, vz = (b.posZ - a.posZ) / ticks;
                if (vx * vx + vz * vz > 0.65 * 0.65) return null;
                maxVertical = Math.max(maxVertical, Math.abs(b.posY - a.posY) / ticks);
                if (i > 1) {
                    int previousTicks = intervals[i - 1];
                    double quantization = (1.0 / ticks + 1.0 / previousTicks) / 32.0;
                    double steering = 0.025 * (ticks + previousTicks);
                    lateralError = Math.max(
                            lateralError, Math.hypot(vx - prevVx, vz - prevVz) / (steering + 1.42 * quantization));
                    if (lateralError > 1) return null;
                }
                prevVx = vx;
                prevVz = vz;
                elapsedTicks += ticks;
            }
            if (maxVertical < 0.08) return null;
            int last = recent.length - 1;
            double y = recent[last].posY;
            double velocity = this.smoothVerticalVelocity(y - recent[0].posY, elapsedTicks);
            if (velocity > MAX_UPWARD_VELOCITY || velocity < -MIN_DOWNWARD_VELOCITY) return null;
            double vy = velocity, verticalError = 0;
            for (int i = last; i > 1; i--) {
                for (int t = 0; t < intervals[i]; t++) {
                    vy = vy / VERTICAL_DRAG + GRAVITY;
                    y -= vy;
                }
                verticalError = Math.max(verticalError, Math.abs(y - recent[i - 1].posY) / (1.0 / 32.0 + 0.014));
                if (verticalError > 1) return null;
            }
            Sample first = recent[0], newest = recent[last];
            return new AirFit(
                    (newest.posX - first.posX) / elapsedTicks,
                    velocity,
                    (newest.posZ - first.posZ) / elapsedTicks,
                    0.85 - 0.19 * (0.7 * verticalError + 0.3 * lateralError));
        }

        private static final class AirFit {
            final double velocityX, velocityY, velocityZ, confidence;

            AirFit(double velocityX, double velocityY, double velocityZ, double confidence) {
                this.velocityX = velocityX;
                this.velocityY = velocityY;
                this.velocityZ = velocityZ;
                this.confidence = confidence;
            }
        }

        // Cache half-tick states per collision snapshot, including out-of-order horizons.
        // State slots are position, vertical velocity, uncertainty, grounded/jumped flags,
        // vertical phase, alternative jump origin, horizontal caps, and free-air flag.
        private double[] resolveTerrainPosition(
                TrackedEntity tracked,
                MotionModel model,
                int index,
                double ticks,
                CollisionCheck collision,
                boolean bow,
                boolean validatedAir) {
            TerrainPath path = tracked.terrainPath;
            if (path == null) tracked.terrainPath = path = new TerrainPath();
            if (path.collision != collision
                    || path.index != index
                    || path.bow != bow
                    || path.validatedAir != validatedAir
                    || Double.doubleToLongBits(path.time) != Double.doubleToLongBits(this.currentTime)) {
                path.collision = collision;
                path.index = index;
                path.bow = bow;
                path.validatedAir = validatedAir;
                path.time = this.currentTime;
                path.count = 0;
                double[] initial = this.predictPosition(tracked, model, index, 0);
                path.recentClimb = false;
                for (Sample sample : tracked.samples) {
                    double age = model.lastSample.time - sample.time;
                    if (age <= 14
                            && initial[1] - sample.posY >= 0.9
                            && Math.hypot(initial[0] - sample.posX, initial[2] - sample.posZ) > 0.25) {
                        path.recentClimb = true;
                        break;
                    }
                }
                boolean grounded = !(model.falling && model.velocityY > 0)
                        && !collision.isPositionClear(initial[0], initial[1] - COLLISION_EPSILON, initial[2]);
                path.bridge = bow ? this.observedBridge(tracked, model, collision, grounded) : null;
                grounded |= path.bridge != null && tracked.onGround;
                path.reboundFloor =
                        bow && path.bridge == null ? this.repeatedJumpFloor(tracked, model, collision) : Double.NaN;
                boolean repeatNow = grounded
                        && !model.stationary
                        && Math.abs(initial[1] - path.reboundFloor) < 0.08
                        && model.timeSinceLastSample < 2;
                path.states[0] = new double[] {
                    initial[0],
                    initial[1],
                    initial[2],
                    repeatNow ? jumpVelocity(tracked) : model.falling ? model.velocityY : 0,
                    repeatNow ? 0.25 : 0,
                    grounded && !repeatNow ? 1 : 0,
                    repeatNow ? 1 : 0,
                    0,
                    initial[0],
                    initial[1],
                    initial[2],
                    Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY,
                    validatedAir && !grounded && collision.isPositionClear(initial[0], initial[1], initial[2]) ? 1 : 0
                };
            }
            if (path.bridge != null) ticks -= Math.max(0, model.timeSinceLastSample - 1);
            else if (model.stationary) return null;
            int step = (int) Math.floor(ticks * 2.0);
            while (path.count < step) {
                int next = path.count + 1;
                path.states[next] = this.advanceTerrain(
                        tracked, model, index, path.count * 0.5, next * 0.5, path.states[path.count], collision);
                path.count = next;
            }
            double[] state = path.states[step];
            if (ticks > step * 0.5) {
                state = this.advanceTerrain(tracked, model, index, step * 0.5, ticks, state, collision);
            }
            double separationSquared =
                    square(state[0] - state[8]) + square(state[1] - state[9]) + square(state[2] - state[10]);
            double ambiguity = state[6] == 0 ? 0 : 0.4 * separationSquared / (1 + separationSquared);
            return new double[] {state[0], state[1], state[2], state[4], ambiguity, state[13]};
        }

        private double[] advanceTerrain(
                TrackedEntity tracked,
                MotionModel model,
                int index,
                double time,
                double nextTime,
                double[] state,
                CollisionCheck collision) {
            double x = state[0], y = state[1], z = state[2], vertical = state[3], uncertainty = state[4];
            boolean grounded = state[5] != 0, jumped = state[6] != 0, freeAir = state[13] != 0;
            double verticalPhase = state[7], jumpX = state[8], jumpY = state[9], jumpZ = state[10];
            BridgeFit bridge = tracked.terrainPath.bridge;
            double dt = nextTime - time;
            double gain = (grounded ? 0.10 : 0.02) * dt;
            double capX = state[11] + gain, capZ = state[12] + gain;
            double dx, dz;
            if (bridge != null) {
                dx = bridge.vx * dt;
                dz = bridge.vz * dt;
            } else {
                double[] previous = this.predictPosition(tracked, model, index, time);
                double[] next = this.predictPosition(tracked, model, index, nextTime);
                dx = next[0] - previous[0];
                dz = next[2] - previous[2];
                dx = Math.copySign(Math.min(Math.abs(dx), capX * dt), dx);
                dz = Math.copySign(Math.min(Math.abs(dz), capZ * dt), dz);
            }
            if (bridge == null && tracked.sneaking && grounded) {
                while (dx != 0 && collision.isPositionClear(x + dx, y - 1, z)) dx = shrinkEdgeDelta(dx);
                while (dz != 0 && collision.isPositionClear(x, y - 1, z + dz)) dz = shrinkEdgeDelta(dz);
                while (dx != 0 && dz != 0 && collision.isPositionClear(x + dx, y - 1, z + dz)) {
                    dx = shrinkEdgeDelta(dx);
                    dz = shrinkEdgeDelta(dz);
                }
            }
            double nextX = x + dx, nextZ = z + dz;
            if (!collision.isPositionClear(nextX, y, nextZ) && grounded) {
                double stepY = y + 0.6 + COLLISION_EPSILON;
                if (collision.isPositionClear(x, stepY, z) && collision.isPositionClear(nextX, stepY, nextZ)) {
                    y = clearVerticalBoundary(collision, nextX, nextZ, stepY, y, 10);
                    uncertainty = Math.max(uncertainty, 0.12);
                } else if (collision.isPositionClear(x, y + 1.01, z)
                        && collision.isPositionClear(nextX, y + 1.01, nextZ)) {
                    vertical = jumpVelocity(tracked);
                    verticalPhase = 0;
                    grounded = false;
                    if (!jumped) {
                        jumpX = x;
                        jumpY = y;
                        jumpZ = z;
                        jumped = true;
                    }
                    uncertainty = Math.max(uncertainty, 0.4);
                }
            }
            if (!grounded) {
                double targetY = y + vertical * dt;
                verticalPhase += dt;
                if (collision.isPositionClear(x, targetY, z)) {
                    y = targetY;
                    if (verticalPhase >= 1.0) {
                        vertical = (vertical - GRAVITY) * VERTICAL_DRAG;
                        verticalPhase -= 1.0;
                    }
                } else {
                    y = clearVerticalBoundary(collision, x, z, y, targetY, 10);
                    grounded = vertical <= 0.0;
                    vertical = 0.0;
                    verticalPhase = 0;
                    if (grounded && !jumped && Math.abs(y - tracked.terrainPath.reboundFloor) < 0.25) {
                        vertical = jumpVelocity(tracked);
                        grounded = false;
                        jumpX = x;
                        jumpY = y;
                        jumpZ = z;
                        jumped = true;
                        uncertainty = Math.max(uncertainty, 0.25);
                    } else {
                        freeAir = false;
                    }
                }
            }
            if (collision.isPositionClear(nextX, y, nextZ)) {
                x = nextX;
                z = nextZ;
            } else {
                freeAir = false;
                if (bridge == null) {
                    if (collision.isPositionClear(nextX, y, z)) x = nextX;
                    else if (collision.isPositionClear(x, y, nextZ)) z = nextZ;
                }
            }
            if (grounded && collision.isPositionClear(x, y - COLLISION_EPSILON, z)) {
                if (bridge != null && collision.isPositionClear(x, y - 1 - COLLISION_EPSILON, z)) {
                    double distance = Math.hypot(dx, dz);
                    double nextY = bridge.surface(x, y, z, dt);
                    if (collision.isPositionClear(x, nextY, z)) y = nextY;
                    uncertainty += bridge.risk * distance;
                } else {
                    grounded = false;
                    verticalPhase = 0;
                    uncertainty = Math.max(uncertainty, 0.15);
                }
            }
            return new double[] {
                x,
                y,
                z,
                vertical,
                uncertainty,
                grounded ? 1 : 0,
                jumped ? 1 : 0,
                verticalPhase,
                jumpX,
                jumpY,
                jumpZ,
                tracked.terrainPath.recentClimb && Math.abs(x - nextX) > 1e-7 ? 0 : capX,
                tracked.terrainPath.recentClimb && Math.abs(z - nextZ) > 1e-7 ? 0 : capZ,
                freeAir && !grounded ? 1 : 0
            };
        }

        private static double shrinkEdgeDelta(double delta) {
            return Math.copySign(Math.max(0.0, Math.abs(delta) - 0.05), delta);
        }

        private static double clearVerticalBoundary(
                CollisionCheck collision, double x, double z, double clearY, double blockedY, int iterations) {
            for (int i = 0; i < iterations; i++) {
                double mid = (clearY + blockedY) * 0.5;
                if (collision.isPositionClear(x, mid, z)) clearY = mid;
                else blockedY = mid;
            }
            return clearY;
        }

        private static double jumpVelocity(TrackedEntity tracked) {
            return Math.min(MAX_UPWARD_VELOCITY, 0.42 + Math.max(0, tracked.jumpBoostAmplifier + 1) * 0.1);
        }

        private static final class TerrainPath {
            boolean recentClimb, bow, validatedAir;
            BridgeFit bridge;
            double reboundFloor;
            final double[][] states = new double[161][];
            CollisionCheck collision;
            int index, count;
            double time;
        }

        private double[] resolveCollisionFreePosition(
                TrackedEntity var1, MotionModel var2, int var3, double var4, CollisionCheck var6) {
            if (var1.cachedCollisionPredicate != var6
                    || var1.cachedPredictionIndex != var3
                    || Double.doubleToLongBits(var1.lastCollisionCheckTime) != Double.doubleToLongBits(this.currentTime)
                    || var4 < var1.collisionCheckedTicks) {
                var1.cachedCollisionPredicate = var6;
                var1.lastCollisionCheckTime = this.currentTime;
                var1.cachedPredictionIndex = var3;
                var1.collisionCheckedTicks = 0.0;
                var1.collisionBlockedTick = Double.MAX_VALUE;
                var1.blockedPosClear = false;
                var1.xBlocked = false;
                var1.zBlocked = false;
                double[] var7 = this.predictPosition(var1, var2, var3, 0);
                var1.safeX = var7[0];
                var1.safeY = var7[1];
                var1.safeZ = var7[2];
                var1.verticalVelocity = 0.0;
            }

            if (var4 >= var1.collisionBlockedTick) {
                if (var1.blockedPosClear) {
                    double[] var22 = this.predictPosition(var1, var2, var3, var4);
                    return new double[] {var22[0], var1.safeY, var22[2]};
                } else {
                    if (var1.xBlocked || var1.zBlocked) {
                        double[] var21 = this.predictPosition(var1, var2, var3, var4);
                        double var8 = var1.xBlocked ? var21[0] : var1.safeX;
                        double var23 = var1.zBlocked ? var21[2] : var1.safeZ;
                        if (var6.isPositionClear(var8, var21[1], var23)) {
                            return new double[] {var8, var21[1], var23};
                        }

                        if (var6.isPositionClear(var8, var1.safeY, var23)) {
                            return new double[] {var8, var1.safeY, var23};
                        }
                    }

                    return new double[] {var1.safeX, var1.safeY, var1.safeZ};
                }
            } else {
                while (var1.collisionCheckedTicks < var4) {
                    double var20 = Math.min(var4, var1.collisionCheckedTicks + 0.5);
                    double[] var9 = this.predictPosition(var1, var2, var3, var20);
                    if (!var2.falling && !var1.placingBlockDown) {
                        var9[1] = this.resolveVerticalPosition(
                                var1, var9[0], var9[2], var20 - var1.collisionCheckedTicks, var6);
                    }

                    if (!var6.isPositionClear(var9[0], var9[1], var9[2])) {
                        double var10 = var1.collisionCheckedTicks;
                        double var12 = var20;
                        double[] var14 = new double[] {var1.safeX, var1.safeY, var1.safeZ};

                        for (int var15 = 0; var15 < 7; var15++) {
                            double var16 = (var10 + var12) * 0.5;
                            double[] var18 = this.predictPosition(var1, var2, var3, var16);
                            if (var6.isPositionClear(var18[0], var18[1], var18[2])) {
                                var10 = var16;
                                var14 = var18;
                            } else {
                                var12 = var16;
                            }
                        }

                        var1.collisionBlockedTick = var12;
                        var1.safeX = var14[0];
                        var1.safeY = var14[1];
                        var1.safeZ = var14[2];
                        var1.blockedPosClear = var6.isPositionClear(var9[0], var14[1], var9[2]);
                        if (var1.blockedPosClear) {
                            if (var9[1] < var14[1]
                                    && var6.isPositionClear(var9[0], var14[1] + COLLISION_EPSILON, var9[2])) {
                                var1.safeY = var14[1] + COLLISION_EPSILON;
                            }

                            double[] var25 = this.predictPosition(var1, var2, var3, var4);
                            return new double[] {var25[0], var1.safeY, var25[2]};
                        }

                        var1.xBlocked = var6.isPositionClear(var9[0], var9[1], var14[2]);
                        var1.zBlocked = var6.isPositionClear(var14[0], var9[1], var9[2]);
                        if (var1.xBlocked || var1.zBlocked) {
                            double[] var24 = this.predictPosition(var1, var2, var3, var4);
                            double var26 = var1.xBlocked ? var24[0] : var14[0];
                            double var27 = var1.zBlocked ? var24[2] : var14[2];
                            if (var6.isPositionClear(var26, var24[1], var27)) {
                                return new double[] {var26, var24[1], var27};
                            }

                            if (var6.isPositionClear(var26, var14[1], var27)) {
                                return new double[] {var26, var14[1], var27};
                            }

                            var1.xBlocked = false;
                            var1.zBlocked = false;
                        }

                        return var14;
                    }

                    var1.collisionCheckedTicks = var20;
                    var1.safeX = var9[0];
                    var1.safeY = var9[1];
                    var1.safeZ = var9[2];
                }

                return new double[] {var1.safeX, var1.safeY, var1.safeZ};
            }
        }

        private double resolveVerticalPosition(
                TrackedEntity var1, double var2, double var4, double var6, CollisionCheck var8) {
            double var9 = var1.safeY;
            if (!var8.isPositionClear(var2, var9, var4)) {
                return var9;
            } else if (!var8.isPositionClear(var2, var9 - COLLISION_EPSILON, var4)) {
                var1.verticalVelocity = 0.0;
                return var9;
            } else {
                double var11 = Math.pow(VERTICAL_DRAG, var6);
                double var13 = (var1.verticalVelocity - GRAVITY * var6) * var11;
                double var15 = var9 + (var1.verticalVelocity + var13) * 0.5 * var6;
                var1.verticalVelocity = var13;
                if (var8.isPositionClear(var2, var15, var4)) {
                    return var15;
                } else {
                    double var17 = clearVerticalBoundary(var8, var2, var4, var9, var15, 8);
                    var1.verticalVelocity = 0.0;
                    return var17 + COLLISION_EPSILON;
                }
            }
        }

        private void resetPathCache(TrackedEntity var1) {
            if (var1.terrainPath != null) var1.terrainPath.collision = null;
            var1.cachedCollisionPredicate = null;
            var1.cachedPredictionIndex = -1;
            var1.collisionCheckedTicks = 0.0;
            var1.collisionBlockedTick = Double.MAX_VALUE;
            var1.blockedPosClear = false;
            var1.xBlocked = false;
            var1.zBlocked = false;
            var1.verticalVelocity = 0.0;
        }

        private void updateCandidateWeights(
                TrackedEntity tracked, Sample previous, double time, double x, double y, double z) {
            double elapsed = time - previous.time;
            if (elapsed <= 0 || elapsed > 10) return;
            MotionModel model = this.buildMotionModel(tracked);
            for (int i = 0; i < tracked.candidateWeights.length; i++) {
                double[] position = this.predictPosition(tracked, model, i, elapsed);
                double error = Math.sqrt(square(position[0] - x) + square(position[1] - y) + square(position[2] - z));
                tracked.candidateWeights[i] = tracked.candidateWeights[i] * 0.78 + Math.min(4, error) * 0.22;
            }
        }

        private MotionModel buildMotionModel(TrackedEntity var1) {
            MotionModel var2 = new MotionModel();
            var2.lastSample = var1.samples.peekLast();
            if (this.terrainAware) var2.recentVelocityPacket = this.hasRecentVelocityPacket(var1);
            if (var2.lastSample != null && !Double.isNaN(this.currentTime)) {
                var2.timeSinceLastSample = clampValue(this.currentTime - var2.lastSample.time, 0.0, 20.0);
            }

            if (var1.samples.size() < 2) {
                if (this.terrainAware && var2.lastSample != null && var2.recentVelocityPacket) {
                    var2.velocityX = var1.hintVelocityX;
                    var2.velocityZ = var1.hintVelocityZ;
                    var2.velocityY = var2.rawVelocityY = var1.hintVelocityY;
                    var2.applyingVelocityPacket = true;
                    var2.falling = Math.abs(var1.hintVelocityY) > 0.001;
                    this.clampModelVelocity(var1, var2);
                } else var2.stationary = true;
                return var2;
            } else {
                Sample[] var3 = var1.samples.toArray(new Sample[var1.samples.size()]);
                Sample var4 = var3[var3.length - 2];
                Sample var5 = var3[var3.length - 1];
                double var7 = clampSampleInterval(var5.time - var4.time);
                var2.velocityX = (var5.posX - var4.posX) / var7;
                var2.rawVelocityY = (var5.posY - var4.posY) / var7;
                var2.velocityY = this.smoothVerticalVelocity(var5.posY - var4.posY, var7);
                var2.velocityZ = (var5.posZ - var4.posZ) / var7;
                if (!this.terrainAware) var2.recentVelocityPacket = this.hasRecentVelocityPacket(var1);
                var2.applyingVelocityPacket = this.terrainAware
                        ? var2.recentVelocityPacket && var4.time < var1.lastVelocitySampleTime
                        : !var2.recentVelocityPacket
                                && var1.hasMovementHint
                                && (Double.isNaN(this.currentTime)
                                        || Double.isNaN(var1.lastVelocitySampleTime)
                                        || this.currentTime - var1.lastVelocitySampleTime
                                                <= VELOCITY_PACKET_WINDOW_TICKS);
                if (var2.applyingVelocityPacket) {
                    if (this.terrainAware) {
                        var2.velocityX = var1.hintVelocityX;
                        var2.velocityZ = var1.hintVelocityZ;
                        double velocity = var1.hintVelocityY;
                        int age = Math.min(4, (int) Math.floor(Math.max(0.0, var5.time - var1.lastVelocitySampleTime)));
                        for (int i = 0; i < age; i++) velocity = (velocity - GRAVITY) * VERTICAL_DRAG;
                        var2.velocityY = var2.rawVelocityY = velocity;
                    } else {
                        var2.velocityX = var2.velocityX * 0.35 + var1.hintVelocityX * 0.65;
                        var2.velocityY = var2.velocityY * 0.35 + var1.hintVelocityY * 0.65;
                        var2.rawVelocityY = var2.rawVelocityY * 0.35 + var1.hintVelocityY * 0.65;
                        var2.velocityZ = var2.velocityZ * 0.35 + var1.hintVelocityZ * 0.65;
                    }
                }

                this.clampModelVelocity(var1, var2);
                if (var3.length >= 3) {
                    Sample var9 = var3[var3.length - 3];
                    double var10 = clampSampleInterval(var4.time - var9.time);
                    double var12 = (var4.posX - var9.posX) / var10;
                    double var16 = (var4.posZ - var9.posZ) / var10;
                    double var18 = Math.max(0.05, (var7 + var10) * 0.5);
                    var2.accelerationX =
                            clampValue((var2.velocityX - var12) / var18, -MAX_ACCELERATION, MAX_ACCELERATION);
                    var2.accelerationZ =
                            clampValue((var2.velocityZ - var16) / var18, -MAX_ACCELERATION, MAX_ACCELERATION);
                    double var20 = Math.sqrt(var12 * var12 + var16 * var16);
                    double var22 = Math.sqrt(var2.velocityX * var2.velocityX + var2.velocityZ * var2.velocityZ);
                    var2.speedDropped = var20 > 0.16 && var22 < var20 * 0.72;
                    var2.speedRetention = this.computeSpeedRetention(var3);
                    var2.turnRate = this.computeTurnRate(var3);
                }

                var2.stationary = this.terrainAware
                        ? !var2.applyingVelocityPacket && (this.isNearlyStill(var3) || var2.timeSinceLastSample >= 4.0)
                        : this.isNearlyStill(var3)
                                || var2.timeSinceLastSample >= 4.0
                                || var1.hasMovementHint && !var2.applyingVelocityPacket;
                if (var2.stationary) {
                    var2.velocityX = 0.0;
                    var2.velocityY = 0.0;
                    var2.rawVelocityY = 0.0;
                    var2.velocityZ = 0.0;
                    var2.accelerationX = 0.0;
                    var2.accelerationZ = 0.0;
                    var2.turnRate = 0.0;
                }

                var2.falling = !var2.stationary
                        && (this.terrainAware && var2.applyingVelocityPacket && Math.abs(var2.velocityY) > 0.001
                                || !var1.onGround && this.hasVerticalMotion(var3, var2));
                var2.straightLineSprint = var1.sprinting
                        && (!var2.falling || var2.speedRetention > 0.85)
                        && this.fitStraightSprint(var3, var2);
                if (var2.straightLineSprint || !var2.falling) var2.speedRetention = 1.0;

                return var2;
            }
        }

        private boolean fitStraightSprint(Sample[] samples, MotionModel model) {
            if (samples.length < 4) return false;
            int start = Math.max(1, samples.length - 8);
            Sample first = samples[start - 1], last = samples[samples.length - 1];
            double dx = last.posX - first.posX, dz = last.posZ - first.posZ;
            double length = Math.hypot(dx, dz), ticks = 0;
            if (length < 0.15) return false;
            for (int i = start; i < samples.length; i++) {
                Sample a = samples[i - 1], b = samples[i];
                double sx = b.posX - a.posX, sz = b.posZ - a.posZ;
                double distance = Math.hypot(sx, sz);
                if (distance < 0.04 || sx * dx + sz * dz < 0.965 * distance * length) return false;
                ticks += clampSampleInterval(b.time - a.time);
            }
            double scale = Math.min(1 / ticks, 0.65 / length);
            model.velocityX = dx * scale;
            model.velocityZ = dz * scale;
            return true;
        }

        private void fitSteadyGround(TrackedEntity tracked, MotionModel model) {
            if (!tracked.onGround
                    || tracked.bridgePose
                    || model.stationary
                    || model.implausible
                    || model.recentVelocityPacket
                    || model.falling
                    || tracked.samples.size() < 5
                    || model.timeSinceLastSample > 2.5) return;
            Iterator<Sample> samples = tracked.samples.descendingIterator();
            Sample latest = samples.next(), previous = latest;
            double[] vx = new double[4], vz = new double[4];
            for (int i = 0; i < vx.length; i++) {
                Sample next = samples.next();
                double interval = previous.time - next.time;
                if (interval < 0.55 || interval > 3.4 || next.posY != latest.posY) return;
                double ticks = clampSampleInterval(interval);
                vx[i] = (previous.posX - next.posX) / ticks;
                vz[i] = (previous.posZ - next.posZ) / ticks;
                previous = next;
            }
            double ticks = clampSampleInterval(latest.time - previous.time);
            double x = (latest.posX - previous.posX) / ticks, z = (latest.posZ - previous.posZ) / ticks;
            double speed = Math.hypot(x, z);
            if (speed < 0.045 || speed > 0.45) return;
            double error = 0;
            for (int i = 0; i < vx.length; i++) error = Math.max(error, Math.hypot(vx[i] - x, vz[i] - z));
            if (error > 0.065) return;
            model.velocityX = x;
            model.velocityZ = z;
            model.groundError = 2 * error;
        }

        private void updateAirborneWeights(TrackedEntity var1, MotionModel var2) {
            if (!var1.fallingInitialized) {
                var1.previousFalling = var2.falling;
                var1.fallingInitialized = true;
            } else if (var1.previousFalling != var2.falling) {
                var1.previousFalling = var2.falling;
                if (var2.falling) {
                    var1.candidateWeights[3] = Math.min(var1.candidateWeights[3], 0.12);
                } else {
                    var1.candidateWeights[4] = Math.min(var1.candidateWeights[4], 0.08);
                }
            }
        }

        private void clampModelVelocity(TrackedEntity var1, MotionModel var2) {
            double var3 = Math.sqrt(var2.velocityX * var2.velocityX + var2.velocityZ * var2.velocityZ);
            if (var3 > 0.65) {
                var2.implausible = true;
            }

            double var5 = var1.hasInputState && var1.usingItem ? 0.11 : 0.65;
            if (var3 > var5 && var3 > 1.0E-6) {
                var2.velocityX *= var5 / var3;
                var2.velocityZ *= var5 / var3;
            }

            double upwardCap = this.terrainAware
                    ? Math.max(
                            MAX_UPWARD_VELOCITY,
                            var1.jumpBoostAmplifier >= 0
                                    ? 0.42 + 0.1 * (var1.jumpBoostAmplifier + 1) + 0.05
                                    : MAX_UPWARD_VELOCITY)
                    : MAX_UPWARD_VELOCITY;
            if (this.terrainAware && var2.recentVelocityPacket)
                upwardCap = Math.max(upwardCap, Math.abs(var1.hintVelocityY) + 0.05);
            if (var2.velocityY > upwardCap
                    || var2.rawVelocityY > upwardCap
                    || var2.velocityY < -MIN_DOWNWARD_VELOCITY
                    || var2.rawVelocityY < -MIN_DOWNWARD_VELOCITY) {
                var2.implausible = true;
            }

            var2.velocityY = clampValue(var2.velocityY, -MIN_DOWNWARD_VELOCITY, upwardCap);
            var2.rawVelocityY = clampValue(var2.rawVelocityY, -MIN_DOWNWARD_VELOCITY, upwardCap);
        }

        private String describeMotionState(TrackedEntity var1, MotionModel var2) {
            if (var2.stationary) {
                return var1.usingItem ? "blocking_still" : "still";
            } else {
                double var3 = Math.toRadians(var1.inputYaw);
                double var5 = var2.velocityX * -Math.sin(var3) + var2.velocityZ * Math.cos(var3);
                double var7 = var2.velocityX * Math.cos(var3) + var2.velocityZ * Math.sin(var3);
                String var9;
                if (Math.abs(var5) > Math.abs(var7) * 1.35) {
                    var9 = var5 >= 0.0 ? "forward" : "backward";
                } else if (Math.abs(var7) > Math.abs(var5) * 1.35) {
                    var9 = var7 >= 0.0 ? "right" : "left";
                } else {
                    var9 = (var5 >= 0.0 ? "forward_" : "backward_") + (var7 >= 0.0 ? "right" : "left");
                }

                String var10 =
                        var1.usingItem ? "blocking_" + var9 : (var1.sprinting ? "sprinting_" : "walking_") + var9;
                if (var2.falling) {
                    var10 = var10
                            + (var1.jumpBoostAmplifier >= 0
                                    ? "_jump_boost_" + (var1.jumpBoostAmplifier + 1)
                                    : "_airborne");
                }

                return var10;
            }
        }

        private double computeTurnRate(Sample[] var1) {
            if (var1.length < 4) {
                return 0.0;
            } else {
                int var2 = Math.max(2, var1.length - 3);
                double var3 = 0.0;
                int var5 = 0;
                int var6 = 0;

                for (int var7 = var2; var7 < var1.length; var7++) {
                    Sample var8 = var1[var7 - 2];
                    Sample var9 = var1[var7 - 1];
                    Sample var10 = var1[var7];
                    double var11 = clampSampleInterval(var9.time - var8.time);
                    double var13 = clampSampleInterval(var10.time - var9.time);
                    double var15 = (var9.posX - var8.posX) / var11;
                    double var17 = (var9.posZ - var8.posZ) / var11;
                    double var19 = (var10.posX - var9.posX) / var13;
                    double var21 = (var10.posZ - var9.posZ) / var13;
                    if (!(Math.sqrt(var15 * var15 + var17 * var17) < 0.05)
                            && !(Math.sqrt(var19 * var19 + var21 * var21) < 0.05)) {
                        double var23 = wrapAngleToPi(Math.atan2(var21, var19) - Math.atan2(var17, var15))
                                / Math.max(0.05, (var11 + var13) * 0.5);
                        if (!(Math.abs(var23) < 0.015)) {
                            int var25 = var23 < 0.0 ? -1 : 1;
                            if (var6 != 0 && var6 != var25) {
                                return 0.0;
                            }

                            var6 = var25;
                            var3 += var23;
                            var5++;
                        }
                    }
                }

                return var5 < 2 ? 0.0 : clampValue(var3 / var5, -0.25, 0.25);
            }
        }

        private boolean isNearlyStill(Sample[] var1) {
            if (var1.length < 4) {
                return false;
            } else {
                int var2 = Math.max(1, var1.length - 4);

                for (int var3 = var2; var3 < var1.length; var3++) {
                    Sample var4 = var1[var3 - 1];
                    Sample var5 = var1[var3];
                    double var6 = clampSampleInterval(var5.time - var4.time);
                    double var8 = Math.sqrt(square(var5.posX - var4.posX) + square(var5.posZ - var4.posZ)) / var6;
                    double var10 = Math.abs(var5.posY - var4.posY) / var6;
                    if (var8 > 0.018 || var10 > 0.025) {
                        return false;
                    }
                }

                return true;
            }
        }

        private boolean hasVerticalMotion(Sample[] var1, MotionModel var2) {
            if (Math.abs(var2.rawVelocityY) > 0.035) {
                return true;
            } else if (var1.length < 3) {
                return false;
            } else {
                Sample var3 = var1[var1.length - 3];
                Sample var4 = var1[var1.length - 2];
                Sample var5 = var1[var1.length - 1];
                double var6 = (var4.posY - var3.posY) / clampSampleInterval(var4.time - var3.time);
                double var8 = (var5.posY - var4.posY) / clampSampleInterval(var5.time - var4.time);
                return Math.abs(var6) > 0.025 && Math.abs(var8) > 0.015;
            }
        }

        private double computeSpeedRetention(Sample[] var1) {
            if (var1.length < 4) {
                return 1.0;
            } else {
                int var2 = Math.max(2, var1.length - 3);
                double var3 = 0.0;
                double var5 = Double.MAX_VALUE;
                double var7 = -Double.MAX_VALUE;
                int var9 = 0;
                for (int var10 = var2; var10 < var1.length; var10++) {
                    Sample var11 = var1[var10 - 2];
                    Sample var12 = var1[var10 - 1];
                    Sample var13 = var1[var10];
                    double var14 = clampSampleInterval(var12.time - var11.time);
                    double var16 = clampSampleInterval(var13.time - var12.time);
                    double var18 = (var12.posX - var11.posX) / var14;
                    double var20 = (var12.posZ - var11.posZ) / var14;
                    double var22 = (var13.posX - var12.posX) / var16;
                    double var24 = (var13.posZ - var12.posZ) / var16;
                    double var26 = Math.sqrt(var18 * var18 + var20 * var20);
                    double var28 = Math.sqrt(var22 * var22 + var24 * var24);
                    if (var26 < 0.05 || var28 < 0.05) return 1.0;
                    double var30 = (var18 * var22 + var20 * var24) / (var26 * var28);
                    if (var30 < 0.985) return 1.0;
                    double var32 = var28 / var26;
                    if (var32 < 0.72 || var32 > 0.975) return 1.0;
                    var5 = Math.min(var5, var32);
                    var7 = Math.max(var7, var32);
                    var3 += var32;
                    var9++;
                }

                return var9 >= 2 && var7 - var5 <= 0.06 ? clampValue(var3 / var9, 0.72, 0.975) : 1.0;
            }
        }

        private double[] predictPosition(TrackedEntity tracked, MotionModel model, int profile, double ticks) {
            Sample last = model.lastSample;
            if (last == null) return new double[3];
            double x = last.posX, y = last.posY, z = last.posZ;
            double vx = model.velocityX, vz = model.velocityZ;
            double linearX = x + vx * ticks, linearZ = z + vz * ticks;
            boolean limitLateral = true;
            switch (profile) {
                case 0:
                    x = linearX;
                    z = linearZ;
                    break;
                case 1:
                    double[] intent = this.terrainAware ? this.validatedGroundIntent(tracked, model, ticks) : null;
                    if (intent != null) {
                        x += intent[0];
                        z += intent[1];
                        limitLateral = false;
                        break;
                    }
                    double accelerating = Math.min(4.0, ticks), coasting = ticks - accelerating;
                    double ax = model.accelerationX, az = model.accelerationZ;
                    double finalX = vx + ax * accelerating, finalZ = vz + az * accelerating;
                    double speed = Math.sqrt(finalX * finalX + finalZ * finalZ);
                    if (speed > 0.45) {
                        finalX *= 0.45 / speed;
                        finalZ *= 0.45 / speed;
                    }
                    x = x + vx * accelerating + 0.5 * ax * accelerating * accelerating + finalX * coasting;
                    z = z + vz * accelerating + 0.5 * az * accelerating * accelerating + finalZ * coasting;
                    break;
                case 2:
                    double horizontalSpeed = Math.sqrt(vx * vx + vz * vz);
                    double turn = model.turnRate;
                    x = linearX;
                    z = linearZ;
                    if (Math.abs(turn) > 1e-4 && horizontalSpeed > 1e-4) {
                        double heading = Math.atan2(vz, vx), radius = horizontalSpeed / turn;
                        x = last.posX + radius * (Math.sin(heading + turn * ticks) - Math.sin(heading));
                        z = last.posZ - radius * (Math.cos(heading + turn * ticks) - Math.cos(heading));
                    }
                    break;
                case 3:
                    double distance = dragDistance(model.speedRetention, ticks);
                    x += vx * distance;
                    z += vz * distance;
                    if (model.falling)
                        y += TERMINAL_VELOCITY * ticks
                                + (model.velocityY - TERMINAL_VELOCITY) * dragDistance(VERTICAL_DRAG, ticks);
                    break;
                default:
                    break;
            }
            double[] position = {x, y, z};
            if (limitLateral && (profile == 1 || profile == 2))
                this.limitLateralOffset(position, linearX, linearZ, ticks);
            this.limitDistanceFromLastSample(position, last, ticks);
            return position;
        }

        private double[] validatedGroundIntent(TrackedEntity tracked, MotionModel model, double lead) {
            if (tracked.samples.size() < 9
                    || !tracked.hasInputState
                    || !tracked.onGround
                    || tracked.usingItem
                    || model.stationary
                    || model.falling
                    || model.implausible
                    || model.recentVelocityPacket
                    || model.applyingVelocityPacket
                    || tracked.hasMovementHint) return null;
            Sample last = tracked.samples.peekLast();
            if (tracked.intentSample != last) {
                Sample[] samples = tracked.samples.toArray(new Sample[tracked.samples.size()]);
                tracked.intentSample = last;
                tracked.intentModel = buildGroundIntent(samples);
                tracked.reversalModel = estimateReversal(samples);
            }
            double[] reversal = tracked.reversalModel;
            if (reversal != null && model.timeSinceLastSample <= reversal[4] + 0.5 && !tracked.sneaking) {
                double along = model.velocityX * reversal[0] + model.velocityZ * reversal[1];
                double tau = Math.max(1.0, reversal[2] * 0.55 - reversal[3] * 0.45);
                double shortened = -tau * Math.expm1(-lead / tau);
                return new double[] {
                    model.velocityX * lead + reversal[0] * along * (shortened - lead),
                    model.velocityZ * lead + reversal[1] * along * (shortened - lead)
                };
            }
            double[] intent = tracked.intentModel;
            if (intent == null
                    || model.timeSinceLastSample > intent[4] + 0.5
                    || (intent[4] > 1.0 && Math.abs(model.turnRate) > 0.025)) return null;
            double factor = groundIntentFactor(lead, intent[4]);
            return new double[] {intent[0] * lead + intent[2] * factor, intent[1] * lead + intent[3] * factor};
        }

        private double[] estimateReversal(Sample[] samples) {
            int n = samples.length;
            Sample last = samples[n - 1];
            double xx = 0, zz = 0, xz = 0;
            double mean = (last.time - samples[0].time) / (n - 1);
            if (mean < 0.65 || mean > 3.4) return null;
            for (int i = 1; i < n; i++) {
                Sample a = samples[i - 1], b = samples[i];
                double dt = b.time - a.time;
                if (dt < 0.45 || dt > mean + 1) return null;
                double x = (b.posX - a.posX) / dt, z = (b.posZ - a.posZ) / dt;
                xx += x * x;
                zz += z * z;
                xz += x * z;
            }
            if (xx + zz < 0.02 || Math.hypot(xx - zz, 2 * xz) < 0.75 * (xx + zz)) return null;
            double angle = 0.5 * Math.atan2(2 * xz, xx - zz), ux = Math.cos(angle), uz = Math.sin(angle);
            int sign = 0, changes = 0;
            double first = 0, recent = 0;
            for (int i = 1; i < n; i++) {
                Sample a = samples[i - 1], b = samples[i];
                double v = ((b.posX - a.posX) * ux + (b.posZ - a.posZ) * uz) / (b.time - a.time);
                if (Math.abs(v) < 0.045) continue;
                int next = v > 0 ? 1 : -1;
                if (sign != 0 && next != sign) {
                    recent = 0.5 * (a.time + b.time);
                    if (changes++ == 0) first = recent;
                }
                sign = next;
            }
            if (changes < 2) return null; // A single reversal is not a repeated strafe.
            double duration = (recent - first) / (changes - 1);
            double age = last.time - recent;
            return age > 1.5 * duration + 2 ? null : new double[] {ux, uz, duration, age, mean};
        }

        private double groundIntentFactor(double lead, double interval) {
            int whole = (int) Math.floor(lead);
            double power = Math.pow(0.546, whole), q = Math.pow(0.546, interval);
            return interval * q * (1.0 - power + (lead - whole) * power * (1.0 - 0.546)) / (1.0 - q);
        }

        private double[] buildGroundIntent(Sample[] samples) {
            int n = samples.length, start = n - 9;
            double modelErr = 0, linearErr = 0;
            double mean = (samples[n - 1].time - samples[start].time) / 8.0;
            double interval = Math.rint(mean);
            if (interval < 1 || interval > 3 || Math.abs(mean - interval) > 0.15) return null;
            for (int i = start + 1; i < n; i++)
                if (Math.abs(samples[i].time - samples[i - 1].time - interval) > 0.4) return null;
            double q = Math.pow(0.546, interval);
            for (int i = start + 2; i + 2 < n; i++) {
                Sample a = samples[i - 2], b = samples[i - 1], c = samples[i], future = samples[i + 2];
                double oldX = (b.posX - a.posX) / interval, oldZ = (b.posZ - a.posZ) / interval;
                double curX = (c.posX - b.posX) / interval, curZ = (c.posZ - b.posZ) / interval;
                double eqX = (curX - q * oldX) / (1 - q), eqZ = (curZ - q * oldZ) / (1 - q);
                double horizon = 2 * interval, factor = groundIntentFactor(horizon, interval);
                double dx = future.posX - c.posX, dz = future.posZ - c.posZ;
                double ex = eqX * horizon + (curX - eqX) * factor - dx;
                double ez = eqZ * horizon + (curZ - eqZ) * factor - dz;
                double lx = curX * horizon - dx, lz = curZ * horizon - dz;
                modelErr += ex * ex + ez * ez;
                linearErr += lx * lx + lz * lz;
            }
            if (linearErr < 0.0004 || modelErr > linearErr * (interval > 1 ? 0.35 : 0.65)) return null;
            Sample a = samples[n - 3], b = samples[n - 2], c = samples[n - 1];
            double oldX = (b.posX - a.posX) / interval, oldZ = (b.posZ - a.posZ) / interval;
            double curX = (c.posX - b.posX) / interval, curZ = (c.posZ - b.posZ) / interval;
            double eqX = (curX - q * oldX) / (1 - q), eqZ = (curZ - q * oldZ) / (1 - q);
            if (Math.hypot(eqX, eqZ) * (1 - 0.546) > 0.3) return null;
            return new double[] {eqX, eqZ, curX - eqX, curZ - eqZ, interval};
        }

        private void limitDistanceFromLastSample(double[] var1, Sample var2, double var3) {
            double var5 = var1[0] - var2.posX;
            double var7 = var1[2] - var2.posZ;
            double var9 = Math.sqrt(var5 * var5 + var7 * var7);
            double var11 = 0.65 * Math.max(0.0, var3);
            if (var9 > var11 && var9 > 1.0E-6) {
                var1[0] = var2.posX + var5 * var11 / var9;
                var1[2] = var2.posZ + var7 * var11 / var9;
            }
        }

        private void limitLateralOffset(double[] position, double linearX, double linearZ, double ticks) {
            double dx = position[0] - linearX, dz = position[2] - linearZ;
            double distance = Math.sqrt(dx * dx + dz * dz), limit = 0.6 + Math.min(1.2, ticks * 0.05);
            if (distance > limit) {
                position[0] = linearX + dx * limit / distance;
                position[2] = linearZ + dz * limit / distance;
            }
        }

        private int selectPredictionIndex(TrackedEntity tracked, MotionModel model) {
            if (model.stationary) return 4;
            if (model.straightLineSprint || model.falling) return 3;
            if (this.terrainAware && this.validatedGroundIntent(tracked, model, 0) != null) return 1;
            if (tracked.usingItem || model.speedDropped) return 0;
            int best = 0;
            double error = Double.MAX_VALUE;
            for (int i = 0; i < tracked.candidateWeights.length - 1; i++) {
                double candidate = tracked.candidateWeights[i];
                if (i == 1 && Math.hypot(model.accelerationX, model.accelerationZ) > 0.025) candidate *= 0.82;
                if (i == 2 && Math.abs(model.turnRate) > 0.035) candidate *= 0.72;
                if (candidate < error) {
                    error = candidate;
                    best = i;
                }
            }
            return best;
        }

        private void resetTrackedMotion(TrackedEntity var1) {
            this.resetCandidateWeights(var1);
            this.clearVelocityPacketState(var1);
            var1.impulseEvidence = -1;
            var1.clearBridgeSneak();
        }

        private void resetCandidateWeights(TrackedEntity var1) {
            for (int var2 = 0; var2 < var1.candidateWeights.length; var2++) {
                var1.candidateWeights[var2] = var2 == 4 ? 0.12 : 0.35;
            }

            var1.fallingInitialized = false;
        }

        private void clearVelocityPacketState(TrackedEntity var1) {
            var1.hasMovementHint = false;
            if (!this.terrainAware) var1.lastVelocitySampleTime = Double.NaN;
            var1.hintTickCount = STALE_VELOCITY_TICKS;
        }

        private boolean hasRecentVelocityPacket(TrackedEntity var1) {
            return var1.hasMovementHint
                    && var1.hintTickCount < STALE_VELOCITY_TICKS
                    && (Double.isNaN(this.currentTime)
                            || Double.isNaN(var1.lastVelocitySampleTime)
                            || this.currentTime - var1.lastVelocitySampleTime <= VELOCITY_PACKET_WINDOW_TICKS);
        }

        private double smoothVerticalVelocity(double displacement, double sampleInterval) {
            int ticks = Math.max(1, Math.min(10, (int) Math.round(sampleInterval)));
            double remaining = Math.pow(VERTICAL_DRAG, ticks);
            return TERMINAL_VELOCITY
                    + (displacement - TERMINAL_VELOCITY * ticks) * remaining * (1 - VERTICAL_DRAG) / (1 - remaining);
        }

        private static double dragDistance(double drag, double ticks) {
            if (drag == 1) return ticks;
            int whole = (int) ticks;
            double remaining = Math.pow(drag, whole);
            return (1 - remaining) / (1 - drag) + (ticks - whole) * remaining;
        }

        private static double clampSampleInterval(double var0) {
            return Math.max(1.0, Math.min(10.0, Math.rint(Math.max(0.0, var0))));
        }

        private static double square(double var0) {
            return var0 * var0;
        }

        private static double clampValue(double var0, double var2, double var4) {
            return Math.max(var2, Math.min(var4, var0));
        }

        private static double wrapAngleToPi(double var0) {
            while (var0 <= -Math.PI) {
                var0 += Math.PI * 2;
            }

            while (var0 > Math.PI) {
                var0 -= Math.PI * 2;
            }

            return var0;
        }

        public interface CollisionCheck {
            boolean isPositionClear(double var1, double var3, double var5);
        }

        private static final class TrackedEntity {
            public final Deque<Sample> samples = new ArrayDeque<>();
            public final double[] candidateWeights;
            public double hintVelocityX;
            public double hintVelocityY;
            public double hintVelocityZ;
            public double lastVelocitySampleTime;
            public boolean hasMovementHint;
            public int hintTickCount;
            public int impulseEvidence = -1;
            public Sample intentSample;
            public double[] intentModel, reversalModel;
            public boolean sneaking, bridgePose, freeAir;
            public double bridgeSneakTime = Double.NEGATIVE_INFINITY;
            public Sample bridgeGround;
            public Sample airSample;
            public AirFit airFit;
            public TerrainPath terrainPath;
            public float inputYaw;
            public boolean usingItem;
            public boolean sprinting;
            public boolean onGround;
            public boolean placingBlockDown;
            public boolean hasInputState;
            public int jumpBoostAmplifier;
            public boolean previousFalling;
            public boolean fallingInitialized;
            public CollisionCheck cachedCollisionPredicate;
            public double lastCollisionCheckTime;
            public int cachedPredictionIndex;
            public double collisionCheckedTicks;
            public double collisionBlockedTick;
            public double safeX;
            public double safeY;
            public double safeZ;
            public double verticalVelocity;
            public boolean blockedPosClear;
            public boolean xBlocked;
            public boolean zBlocked;

            TrackedEntity() {
                this.candidateWeights = new double[] {0.35, 0.35, 0.35, 0.35, 0.12};
                this.lastVelocitySampleTime = Double.NaN;
                this.jumpBoostAmplifier = -1;
                this.lastCollisionCheckTime = Double.NaN;
                this.cachedPredictionIndex = -1;
                this.collisionBlockedTick = Double.MAX_VALUE;
            }

            void clearBridgeSneak() {
                this.bridgeSneakTime = Double.NEGATIVE_INFINITY;
                this.bridgeGround = null;
            }
        }

        private static final class MotionModel {
            double groundError = Double.NaN;
            public Sample lastSample;
            public double velocityX;
            public double velocityY;
            public double rawVelocityY;
            public double velocityZ;
            public double accelerationX;
            public double accelerationZ;
            public double turnRate;
            public double timeSinceLastSample;
            public boolean falling;
            public boolean stationary;
            public boolean speedDropped;
            public boolean implausible;
            public boolean applyingVelocityPacket;
            public boolean recentVelocityPacket;
            public boolean straightLineSprint;
            public double speedRetention = 1.0;

            MotionModel() {}
        }

        private static final class Sample {
            public final double time;
            public final double posX;
            public final double posY;
            public final double posZ;

            Sample(double time, double posX, double posY, double posZ) {
                this.time = time;
                this.posX = posX;
                this.posY = posY;
                this.posZ = posZ;
            }
        }
    }
}
