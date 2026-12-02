package pool.party.feral.lag.queue.node.impl;

import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import net.minecraft.network.packet.Packet;
import org.jetbrains.annotations.NotNull;
import pool.party.feral.lag.api.EnumLagDirection;
import pool.party.feral.lag.handler.AbstractFastTrackProvider;
import pool.party.feral.lag.queue.node.api.AbstractLagNode;

public final class PacketLagNode extends AbstractLagNode {
    @NotNull
    private final Packet<?> packet;

    @NotNull
    private final EnumLagDirection direction;

    private final boolean sendWithoutEvent;
    private final long queuedAtMs;
    private UnaryOperator<Packet<?>> transform;
    private Consumer<Packet<?>> dispatch;

    public void dispatchWith(Consumer<Packet<?>> dispatch) {
        this.dispatch = dispatch;
    }

    public void transformOnRelease(UnaryOperator<Packet<?>> transform) {
        this.transform = transform;
    }

    public boolean needsClientThread() {
        return this.transform != null;
    }

    public PacketLagNode(@NotNull Packet<?> packet, @NotNull EnumLagDirection direction) {
        this(packet, direction, false);
    }

    public PacketLagNode(@NotNull Packet<?> packet, @NotNull EnumLagDirection direction, boolean sendWithoutEvent) {
        this.packet = packet;
        this.direction = direction;
        this.sendWithoutEvent = sendWithoutEvent;
        this.queuedAtMs = System.currentTimeMillis();
    }

    public long getQueuedAtMs() {
        return this.queuedAtMs;
    }

    public void goThrough(@NotNull AbstractFastTrackProvider fastTrack) {
        Packet<?> outgoing = this.transform == null ? this.packet : this.transform.apply(this.packet);
        this.transform = null;
        if (outgoing == null) return;
        if (this.dispatch != null) {
            Consumer<Packet<?>> callback = this.dispatch;
            this.dispatch = null;
            callback.accept(outgoing);
            return;
        }
        if (this.direction == EnumLagDirection.OUTBOUND && this.sendWithoutEvent) {
            fastTrack.replayNoEvent(outgoing);
            return;
        }
        fastTrack.replayPacket(outgoing, this.direction);
    }
}
