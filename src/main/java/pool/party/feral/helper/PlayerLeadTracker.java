package pool.party.feral.helper;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.DoubleFunction;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.entity.living.effect.StatusEffectInstance;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.BowItem;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket.BlockUpdate;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * Tracks player movement from packets and client ticks. Projectile aiming can opt into
 * terrain-aware paths without changing the predictions for existing callers.
 */
public final class PlayerLeadTracker {
    private static final double MAX_POSITION_DRIFT_SQUARED = 2.25;
    private final Minecraft mc = Minecraft.getInstance();
    private final LeadPrediction.EntityPositionTracker positions = new LeadPrediction.EntityPositionTracker();
    private final LeadPrediction.MotionPredictor predictor;
    private final boolean terrainAware;
    private final Map<Integer, PlayerEntity> tracked = new HashMap<>();
    private final Set<Integer> seen = new HashSet<>();
    private final Set<Integer> retired = new HashSet<>();
    // Remember identity across resets without keeping a disconnected world alive.
    private WeakReference<World> lastWorld = new WeakReference<>(null);
    private double smoothedPingMs;
    private int fallbackPingTicks;

    public PlayerLeadTracker() {
        this(false);
    }

    public PlayerLeadTracker(boolean terrainAware) {
        this.terrainAware = terrainAware;
        this.predictor = new LeadPrediction.MotionPredictor(terrainAware);
    }

    public void onPacket(Packet<?> packet) {
        this.positions.onPacketReceived(packet, this.mc.world, this.terrainAware);
    }

    public void onTerrainPacket(Packet<?> packet) {
        if (!(packet instanceof BlockUpdateS2CPacket || packet instanceof BlocksUpdateS2CPacket)) return;
        World world = this.mc.world;
        if (world == null) return;
        double time = System.nanoTime() / 5.0E7;
        // Inspect the old block state on the client thread, ahead of the packet's own world update.
        this.mc.executeTask(() -> {
            if (world != this.mc.world || world != this.lastWorld.get()) return;
            if (packet instanceof BlockUpdateS2CPacket) {
                BlockUpdateS2CPacket update = (BlockUpdateS2CPacket) packet;
                this.recordSupport(world, time, update.getPos(), update.getBlockState());
            } else {
                for (BlockUpdate update : ((BlocksUpdateS2CPacket) packet).getUpdates()) {
                    this.recordSupport(world, time, update.getBlockPos(), update.getBlockState());
                }
            }
        });
    }

    private void recordSupport(World world, double time, BlockPos pos, BlockState state) {
        if (state.getBlock().getMaterial().blocksMovement()
                && !world.getBlockState(pos).getBlock().getMaterial().blocksMovement()) {
            this.predictor.recordSupport(time, pos.getX() + 0.5, pos.getY() + 1, pos.getZ() + 0.5);
        }
    }

    public void reset() {
        this.positions.clear();
        this.predictor.resetAll();
        this.tracked.clear();
        this.seen.clear();
        this.retired.clear();
        this.smoothedPingMs = 0.0;
        this.fallbackPingTicks = 0;
    }

    public void tick() {
        this.tick(false, null);
    }

    public boolean tick(boolean trackBow, PlayerEntity target) {
        return this.tick(trackBow, target, 0);
    }

    /** Returns whether the current target retained its sample history and still belongs to this world. */
    public boolean tick(boolean trackBow, PlayerEntity target, double fallbackPingMs) {
        if (this.lastWorld.get() != this.mc.world) {
            this.lastWorld = new WeakReference<>(this.mc.world);
            this.reset();
        }
        if (this.mc.player == null || this.mc.world == null) return false;
        this.flush();
        int targetId = target == null ? -1 : target.getNetworkId();
        boolean invalidated = false;
        for (int id : this.positions.pollRemovedEntityIds()) {
            this.predictor.removeEntity(id);
            this.tracked.remove(id);
            if (this.terrainAware) this.retired.add(id);
            invalidated |= targetId == id;
        }

        this.seen.clear();
        boolean trackFreeAir = trackBow && isBow(this.mc.player.getItemInHand());
        for (PlayerEntity p : this.mc.world.players) {
            if (p == this.mc.player) continue;
            int id = p.getNetworkId();
            this.seen.add(id);
            PlayerEntity previous = this.tracked.put(id, p);
            if (p.removed || p.deathTicks > 0 || p.getHealth() <= 0.0F) {
                this.predictor.removeEntity(id);
                this.positions.removeEntity(id);
                if (this.terrainAware) this.retired.add(id);
                invalidated |= targetId == id;
                continue;
            }
            double x = p.lastKnownX / 32.0;
            double y = p.lastKnownY / 32.0;
            double z = p.lastKnownZ / 32.0;
            if (this.retired.remove(id) || previous != null && previous != p) {
                // Same id, new entity object (respawn / re-track): start over.
                this.predictor.removeEntity(id);
                this.positions.removeEntity(id);
                this.positions.forceSample(id, x, y, z);
                invalidated |= targetId == id;
            }
            StatusEffectInstance jump = p.getEffectInstance(StatusEffect.JUMP_BOOST);
            ItemStack held = p.getItemInHand();
            boolean slowed = p.isSwordBlocking() || p.hasItemInUse() && isBow(p.getItemInUse());
            BlockItem block = held != null && held.getItem() instanceof BlockItem ? (BlockItem) held.getItem() : null;
            boolean holdingBridgeBlock = trackBow
                    && !slowed
                    && block != null
                    && held.size > 0
                    && block.getBlock().getMaterial().blocksMovement();
            boolean usesTerrain = (holdingBridgeBlock || trackFreeAir)
                    && !p.isRiding()
                    && !p.abilities.flying
                    && !p.isInWater()
                    && !p.isClimbing()
                    && !p.isInLava();
            this.predictor.updateMotionStateInternal(
                    id,
                    p.headYaw,
                    slowed,
                    p.isSprinting(),
                    p.onGround,
                    jump == null ? -1 : jump.getAmplifier(),
                    block != null && p.pitch > 70.0F,
                    this.terrainAware && p.isSneaking(),
                    usesTerrain && holdingBridgeBlock,
                    usesTerrain && trackFreeAir);
            if (!this.predictor.hasSamples(id)) {
                this.positions.trackInitialPosition(id, x, y, z);
            } else if (this.predictor.computeSquaredDistanceToLastSample(id, x, y, z) > MAX_POSITION_DRIFT_SQUARED) {
                this.predictor.removeEntity(id);
                this.positions.forceSample(id, x, y, z);
            }
        }
        this.tracked.keySet().retainAll(this.seen);
        if (this.terrainAware && target != null && !this.seen.contains(targetId)) {
            this.predictor.removeEntity(targetId);
        }

        this.updatePing(fallbackPingMs);
        return target != null && !invalidated && this.tracked.get(targetId) == target;
    }

    private void updatePing(double fallbackPingMs) {
        PlayerInfo info = this.mc.getNetworkHandler() == null
                ? null
                : this.mc.getNetworkHandler().getOnlinePlayer(this.mc.player.getUuid());
        int ping = info == null ? -1 : info.getPing();
        if (fallbackPingMs > 0 && !this.mc.isSingleplayer() && this.maskedPing(ping)) {
            this.smoothedPingMs = fallbackPingMs;
            this.fallbackPingTicks++;
            return;
        }
        // Never blend the configured fallback into real measurements.
        if (this.fallbackPingTicks > 0) {
            this.smoothedPingMs = 0;
            this.fallbackPingTicks = 0;
        }
        if (ping >= 0) {
            double sample = Math.min(1000, ping);
            this.smoothedPingMs = this.smoothedPingMs == 0.0 ? sample : this.smoothedPingMs * 0.85 + sample * 0.15;
        }
    }

    private boolean maskedPing(int ping) {
        if (ping <= 1) return true;
        // Some servers give everyone the same positive placeholder. Ignore uninitialized
        // entries and require more than a pair of players who happen to share a ping.
        int matching = 0;
        for (PlayerInfo entry : this.mc.getNetworkHandler().getOnlinePlayers()) {
            int other = entry.getPing();
            if (other <= 1) continue;
            if (other != ping) return false;
            matching++;
        }
        return matching >= 4;
    }

    public int getFallbackPingTicks() {
        return this.fallbackPingTicks;
    }

    /** Round-trip ping in ticks, including any active fallback. */
    public double getPingTicks() {
        return this.smoothedPingMs / 50.0;
    }

    public double getOneWayLatencyTicks() {
        return this.smoothedPingMs / 100.0;
    }

    public boolean hasPendingTeleport(PlayerEntity target) {
        return this.positions.hasPendingTeleport(target.getNetworkId());
    }

    public void flush() {
        this.positions.flushToPredictor(this.predictor);
        this.predictor.setCurrentTime(System.nanoTime() / 5.0E7);
    }

    public boolean hasRecentVelocity(PlayerEntity target) {
        return this.predictor.hasRecentVelocity(target.getNetworkId());
    }

    public boolean hasObservedAirborne(PlayerEntity target) {
        return this.predictor.hasObservedAirborne(target.getNetworkId());
    }

    /** The collision probe stays the same for all flight times tested by a solve. */
    public DoubleFunction<LeadPrediction.TargetPrediction> forecast(PlayerEntity target, boolean bow) {
        return this.forecast(target, bow, false);
    }

    public DoubleFunction<LeadPrediction.TargetPrediction> forecast(PlayerEntity target, boolean bow, boolean loft) {
        World world = this.mc.world;
        int id = target.getNetworkId();
        LeadPrediction.MotionPredictor.CollisionCheck collision =
                (x, y, z) -> world == this.mc.world && isClear(world, target, x, y, z);
        return this.predictor.forecast(
                id, loft ? new LoftCollisions(collision) : collision, bow && this.terrainAware, loft);
    }

    // Refining an arc repeatedly rewinds the prediction and walks the same positions.
    // Keep exact answers for this forecast only; a hash collision simply replaces a slot.
    private static final class LoftCollisions implements LeadPrediction.MotionPredictor.CollisionCheck {
        private static final int SIZE = 256;
        private final LeadPrediction.MotionPredictor.CollisionCheck query;
        private final double[] positions = new double[SIZE * 3];
        private final byte[] results = new byte[SIZE];

        LoftCollisions(LeadPrediction.MotionPredictor.CollisionCheck query) {
            this.query = query;
        }

        @Override
        public boolean isPositionClear(double x, double y, double z) {
            int hash = (Double.hashCode(x) * 31 + Double.hashCode(y)) * 31 + Double.hashCode(z);
            int slot = (hash ^ (hash >>> 16)) & (SIZE - 1);
            int i = slot * 3;
            if (results[slot] != 0 && positions[i] == x && positions[i + 1] == y && positions[i + 2] == z) {
                return results[slot] > 0;
            }
            boolean clear = query.isPositionClear(x, y, z);
            positions[i] = x;
            positions[i + 1] = y;
            positions[i + 2] = z;
            results[slot] = (byte) (clear ? 1 : -1);
            return clear;
        }
    }

    /**
     * Offset from the player's current client position to where the server will have them
     * {@code ticks} from now, or {@code null} while there's no data yet.
     */
    public Vec3d lead(PlayerEntity p, double ticks) {
        LeadPrediction.TargetPrediction tp =
                this.predictor.predict(p.getNetworkId(), ticks, (x, y, z) -> isClear(this.mc.world, p, x, y, z));
        return tp == null ? null : new Vec3d(tp.getX() - p.x, tp.getY() - p.y, tp.getZ() - p.z);
    }

    private static boolean isClear(World world, PlayerEntity player, double x, double y, double z) {
        double half = player.width * 0.5;
        Box box = new Box(x - half, y, z - half, x + half, y + player.height, z + half);
        return world != null && world.getCollisions(player, box).isEmpty();
    }

    private static boolean isBow(ItemStack stack) {
        return stack != null && stack.getItem() instanceof BowItem;
    }
}
