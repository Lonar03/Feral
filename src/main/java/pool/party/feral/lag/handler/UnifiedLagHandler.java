package pool.party.feral.lag.handler;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.util.math.Vec3d;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.event.SendPacketEvent;
import pool.party.feral.lag.api.EnumLagDirection;
import pool.party.feral.lag.api.LagRequest;
import pool.party.feral.lag.queue.BiTrackLagNodeQueue;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.PacketUtils;

public final class UnifiedLagHandler extends AbstractFastTrackProvider {
    @NotNull
    private final BiTrackLagNodeQueue queue = new BiTrackLagNodeQueue(this);

    @NotNull
    private final Set<Packet<?>> packetFastTrack =
            Collections.newSetFromMap(Collections.synchronizedMap(new IdentityHashMap<>()));

    @Nullable
    private volatile Vec3d serverPosition;

    private final ThreadLocal<Set<Packet<?>>> recoveryReplay =
            ThreadLocal.withInitial(() -> Collections.newSetFromMap(new IdentityHashMap<>()));
    private final AtomicBoolean drainScheduled = new AtomicBoolean();
    private final Queue<Runnable> clientReleases = new ConcurrentLinkedQueue<>();

    public void requestLag(@NotNull LagRequest request) {
        this.queue.requestLag(request);
    }

    public void beginRecovery(LagRequest request) {
        this.queue.beginRecovery(request);
    }

    public void finishRecovery(LagRequest request, @Nullable UnaryOperator<Packet<?>> transform) {
        this.queue.finishRecovery(request, transform);
    }

    public boolean holdRecoveryPacket(Packet<?> packet) {
        return !this.recoveryReplay.get().contains(packet) && this.queue.holdRecoveryPacket(packet);
    }

    public boolean holdRecoveryDispatch(Packet<?> packet, Consumer<Packet<?>> dispatch) {
        if (this.recoveryReplay.get().contains(packet)) return false;
        return this.queue.holdRecoveryDispatch(
                packet,
                outgoing -> replay(outgoing, () -> {
                    this.updateServerPosition(outgoing);
                    dispatch.accept(outgoing);
                }));
    }

    @Override
    public void replayNoEvent(Packet<?> packet) {
        replay(packet, () -> {
            this.updateServerPosition(packet);
            PacketUtils.sendPacketNoEvent(packet);
        });
    }

    private void replay(Packet<?> packet, Runnable action) {
        Set<Packet<?>> packets = this.recoveryReplay.get();
        boolean added = packets.add(packet);
        try {
            action.run();
        } finally {
            if (added) packets.remove(packet);
            if (packets.isEmpty()) this.recoveryReplay.remove();
        }
    }

    @Override
    public void replayPacket(Packet<?> packet, EnumLagDirection direction) {
        replay(packet, () -> {
            try {
                super.replayPacket(packet, direction);
            } finally {
                this.packetFastTrack.remove(packet);
            }
        });
    }

    @Override
    public boolean canTransformNow() {
        return Minecraft.getInstance().isOnSameThread();
    }

    @Override
    public void scheduleRelease(Runnable operation) {
        // The lag track lock is held here. Vanilla runs scheduled tasks under its own queue lock.
        this.clientReleases.add(operation);
    }

    @Override
    public void scheduleDrain() {
        this.drainScheduled.set(true);
    }

    public void sendThroughLag(@NotNull Packet<?> packet) {
        if (Minecraft.getInstance().getNetworkHandler() != null) {
            if (!this.queue.tick(packet, EnumLagDirection.OUTBOUND, true)) {
                PacketUtils.sendPacketNoEvent(packet);
            }
        }
    }

    public boolean isBuffering() {
        return this.queue.isBuffering();
    }

    public boolean isBufferingOutbound() {
        return this.queue.isBufferingOutbound();
    }

    public void releaseExpiredPackets(@NotNull EnumLagDirection direction, long maxAgeMs) {
        this.queue.releaseExpiredPackets(direction, maxAgeMs);
    }

    public void releaseNextPacket(@NotNull EnumLagDirection direction) {
        this.queue.releaseNextPacket(direction);
    }

    @Nullable
    public Vec3d getLastReleasedServerPosition() {
        return this.serverPosition;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onSendPacket(@NotNull SendPacketEvent event) {
        if (Minecraft.getInstance().getNetworkHandler() == null) {
            this.queue.clear();
            this.clearServerPositions();
        } else {
            Packet<?> packet = event.getPacket();
            boolean fastTracked = this.consumeFastTrack(packet);
            if (!event.isCanceled()) {
                if (fastTracked) {
                    this.updateServerPosition(packet);
                } else if (this.queue.tick(packet, EnumLagDirection.OUTBOUND)) {
                    event.setCanceled(true);
                } else {
                    this.updateServerPosition(packet);
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onReceivePacket(@NotNull ReceivePacketEvent event) {
        if (Minecraft.getInstance().getNetworkHandler() == null) {
            this.queue.clear();
            this.clearServerPositions();
        } else {
            Packet<?> packet = event.getPacket();
            boolean fastTracked = this.consumeFastTrack(packet);
            if (!event.isCanceled()) {
                if (!fastTracked) {
                    if (this.queue.tick(packet, EnumLagDirection.INBOUND)) {
                        event.setCanceled(true);
                    }
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onGameTick(@NotNull GameTickEvent event) {
        this.drainOnClient();
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.START
                && (this.drainScheduled.get() || !this.clientReleases.isEmpty())) this.drainOnClient();
    }

    private void drainOnClient() {
        this.drainScheduled.set(false);
        if (Minecraft.getInstance().getNetworkHandler() == null) {
            this.queue.clear();
            this.clearServerPositions();
        } else {
            for (Runnable operation; (operation = this.clientReleases.poll()) != null; ) operation.run();
            this.queue.tick(null, null);
        }
    }

    @Override
    public void forPacket(@NotNull Packet<?> packet) {
        this.packetFastTrack.add(packet);
    }

    private boolean consumeFastTrack(@NotNull Packet<?> packet) {
        return this.packetFastTrack.remove(packet);
    }

    private void updateServerPosition(@NotNull Packet<?> packet) {
        if (packet instanceof PlayerMoveC2SPacket) {
            PlayerMoveC2SPacket movementPacket = (PlayerMoveC2SPacket) packet;
            if (movementPacket.hasPos()) {
                this.serverPosition = new Vec3d(movementPacket.getX(), movementPacket.getMinY(), movementPacket.getZ());
            }
        }
    }

    private void clearServerPositions() {
        this.serverPosition = null;
        this.packetFastTrack.clear();
        this.clientReleases.clear();
        this.recoveryReplay.remove();
    }
}
