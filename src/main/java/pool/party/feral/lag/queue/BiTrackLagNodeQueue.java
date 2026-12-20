package pool.party.feral.lag.queue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import net.minecraft.network.packet.Packet;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import pool.party.feral.lag.api.EnumLagDirection;
import pool.party.feral.lag.api.LagRequest;
import pool.party.feral.lag.handler.AbstractFastTrackProvider;
import pool.party.feral.lag.queue.node.api.AbstractLagNode;
import pool.party.feral.lag.queue.node.impl.AddRequestLagNode;
import pool.party.feral.lag.queue.node.impl.PacketLagNode;

public final class BiTrackLagNodeQueue {
    @NotNull
    private final BiTrackLagNodeQueue.TrackState incomingState;

    @NotNull
    private final BiTrackLagNodeQueue.TrackState outgoingState;

    public BiTrackLagNodeQueue(@NotNull AbstractFastTrackProvider fastTrackProvider) {
        this.incomingState = new BiTrackLagNodeQueue.TrackState(fastTrackProvider);
        this.outgoingState = new BiTrackLagNodeQueue.TrackState(fastTrackProvider);
    }

    public void clear() {
        this.incomingState.clear();
        this.outgoingState.clear();
    }

    public boolean isBuffering() {
        return this.incomingState.isBuffering() || this.outgoingState.isBuffering();
    }

    public boolean isBufferingOutbound() {
        return this.outgoingState.isBuffering();
    }

    public boolean tick(@Nullable Packet<?> packet, @Nullable EnumLagDirection direction) {
        return this.tick(packet, direction, false);
    }

    public boolean tick(@Nullable Packet<?> packet, @Nullable EnumLagDirection direction, boolean sendWithoutEvent) {
        if (packet == null != (direction == null)) {
            throw new NullPointerException();
        }

        if (direction == null) {
            this.incomingState.tick(null, null, false);
            this.outgoingState.tick(null, null, false);
            return false;
        }

        switch (direction) {
            case INBOUND:
                return this.incomingState.tick(packet, direction, false);
            case OUTBOUND:
                return this.outgoingState.tick(packet, direction, sendWithoutEvent);
            default:
                return false;
        }
    }

    public void requestLag(@NotNull LagRequest request) {
        for (EnumLagDirection direction : request.getDirections()) {
            switch (direction) {
                case INBOUND:
                    this.incomingState.addRequest(request);
                    break;
                case OUTBOUND:
                    this.outgoingState.addRequest(request);
            }
        }
    }

    /** Recovery owns the outbound backlog starting at the oldest active request. */
    public void beginRecovery(LagRequest request) {
        synchronized (this.outgoingState) {
            TrackState state = this.outgoingState;
            state.recovery = request;
            state.recoveryPackets = Collections.newSetFromMap(new IdentityHashMap<>());
            boolean eligible = state.currentlyAwaiting != null
                    && !state.currentlyAwaiting.getTimeout().isTimedOut();
            for (AbstractLagNode node : state.track) {
                if (!eligible
                        && node instanceof AddRequestLagNode
                        && !((AddRequestLagNode) node).getRequest().getTimeout().isTimedOut()) {
                    eligible = true;
                } else if (eligible && node instanceof PacketLagNode) {
                    state.recoveryPackets.add((PacketLagNode) node);
                }
            }
            state.addRequest(request);
        }
    }

    public void finishRecovery(LagRequest request, @Nullable UnaryOperator<Packet<?>> transform) {
        synchronized (this.outgoingState) {
            TrackState state = this.outgoingState;
            if (state.recovery != request) return;
            if (transform != null) {
                for (AbstractLagNode node : state.track) {
                    if (node instanceof PacketLagNode && state.recoveryPackets.contains(node)) {
                        ((PacketLagNode) node).transformOnRelease(transform);
                    }
                }
            }
            request.getTimeout().forceTimeOut();
            state.recovery = null;
            state.recoveryPackets = null;
            state.tick(null, null, false);
        }
    }

    public boolean holdRecoveryPacket(Packet<?> packet) {
        synchronized (this.outgoingState) {
            return this.outgoingState.recovery != null
                    && this.outgoingState.tick(packet, EnumLagDirection.OUTBOUND, true);
        }
    }

    public boolean holdRecoveryDispatch(Packet<?> packet, Consumer<Packet<?>> dispatch) {
        synchronized (this.outgoingState) {
            TrackState state = this.outgoingState;
            if (state.recovery == null) return false;
            PacketLagNode node = new PacketLagNode(packet, EnumLagDirection.OUTBOUND, true);
            node.dispatchWith(dispatch);
            state.recoveryPackets.add(node);
            state.track.add(node);
            return true;
        }
    }

    public void releaseExpiredPackets(@NotNull EnumLagDirection direction, long maxAgeMs) {
        switch (direction) {
            case INBOUND:
                this.incomingState.releaseExpiredPackets(maxAgeMs);
                break;
            case OUTBOUND:
                this.outgoingState.releaseExpiredPackets(maxAgeMs);
        }
    }

    public void releaseNextPacket(@NotNull EnumLagDirection direction) {
        switch (direction) {
            case INBOUND:
                this.incomingState.releaseNextPacket();
                break;
            case OUTBOUND:
                this.outgoingState.releaseNextPacket();
        }
    }

    private static final class TrackState {
        @NotNull
        private final LinkedList<AbstractLagNode> track = new LinkedList<>();

        @NotNull
        private final AbstractFastTrackProvider fastTrackProvider;

        @Nullable
        private LagRequest currentlyAwaiting = null;

        private LagRequest recovery;
        private Set<PacketLagNode> recoveryPackets;

        private TrackState(@NotNull AbstractFastTrackProvider fastTrackProvider) {
            this.fastTrackProvider = fastTrackProvider;
        }

        private synchronized void addRequest(@NotNull LagRequest request) {
            this.track.add(new AddRequestLagNode(request));
        }

        private synchronized boolean isBuffering() {
            return !this.track.isEmpty()
                    || this.currentlyAwaiting != null
                            && !this.currentlyAwaiting.getTimeout().isTimedOut();
        }

        private synchronized boolean tick(
                @Nullable Packet<?> packet, @Nullable EnumLagDirection direction, boolean sendWithoutEvent) {
            if (!this.track.isEmpty()
                    || this.currentlyAwaiting != null
                            && !this.currentlyAwaiting.getTimeout().isTimedOut()) {
                if (packet != null) {
                    PacketLagNode node = new PacketLagNode(packet, direction, sendWithoutEvent);
                    if (this.recoveryPackets != null) this.recoveryPackets.add(node);
                    this.track.add(node);
                }

                LagRequest awaiting = this.currentlyAwaiting;

                try {
                    while (awaiting == null || awaiting.getTimeout().isTimedOut()) {
                        if (!this.track.isEmpty()
                                && this.track.getFirst() instanceof PacketLagNode
                                && ((PacketLagNode) this.track.getFirst()).needsClientThread()
                                && !this.fastTrackProvider.canTransformNow()) {
                            this.fastTrackProvider.scheduleDrain();
                            break;
                        }
                        AbstractLagNode popped = this.pop();
                        if (popped == null) {
                            awaiting = null;
                            break;
                        }

                        if (popped instanceof PacketLagNode) {
                            if (this.recoveryPackets != null) this.recoveryPackets.remove(popped);
                            ((PacketLagNode) popped).goThrough(this.fastTrackProvider);
                        } else if (popped instanceof AddRequestLagNode) {
                            awaiting = ((AddRequestLagNode) popped).getRequest();
                        }
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }

                this.currentlyAwaiting = awaiting;
                return true;
            } else {
                this.currentlyAwaiting = null;
                return false;
            }
        }

        private synchronized void releaseExpiredPackets(long maxAgeMs) {
            if (!this.fastTrackProvider.canTransformNow()
                    && this.track.stream()
                            .anyMatch(n -> n instanceof PacketLagNode && ((PacketLagNode) n).needsClientThread())) {
                this.fastTrackProvider.scheduleRelease(() -> this.releaseExpiredPackets(maxAgeMs));
                return;
            }
            long cutoff = System.currentTimeMillis() - maxAgeMs;
            List<PacketLagNode> toRelease = new ArrayList<>();

            for (Iterator<AbstractLagNode> iterator = this.track.iterator(); iterator.hasNext(); ) {
                AbstractLagNode node = iterator.next();
                if (node instanceof PacketLagNode) {
                    PacketLagNode pkt = (PacketLagNode) node;
                    if (pkt.getQueuedAtMs() <= cutoff
                            && (this.recoveryPackets == null || !this.recoveryPackets.contains(node))) {
                        toRelease.add(pkt);
                        iterator.remove();
                    }
                }
            }

            if (!toRelease.isEmpty()) {
                for (PacketLagNode pkt : toRelease) {
                    pkt.goThrough(this.fastTrackProvider);
                }
            }
        }

        private synchronized void releaseNextPacket() {
            for (Iterator<AbstractLagNode> iterator = this.track.iterator(); iterator.hasNext(); ) {
                AbstractLagNode node = iterator.next();
                if (node instanceof PacketLagNode) {
                    if (this.recoveryPackets != null && this.recoveryPackets.contains(node)) return;
                    PacketLagNode packetLagNode = (PacketLagNode) node;
                    if (packetLagNode.needsClientThread() && !this.fastTrackProvider.canTransformNow()) {
                        this.fastTrackProvider.scheduleRelease(this::releaseNextPacket);
                        return;
                    }
                    iterator.remove();
                    packetLagNode.goThrough(this.fastTrackProvider);
                    return;
                }
            }
        }

        private synchronized void clear() {
            if (this.recovery != null) this.recovery.getTimeout().forceTimeOut();
            this.recovery = null;
            this.recoveryPackets = null;
            this.track.clear();
            this.currentlyAwaiting = null;
        }

        @Nullable
        private AbstractLagNode pop() {
            return this.track.pollFirst();
        }
    }
}
