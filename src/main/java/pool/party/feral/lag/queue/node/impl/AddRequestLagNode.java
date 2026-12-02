package pool.party.feral.lag.queue.node.impl;

import org.jetbrains.annotations.NotNull;
import pool.party.feral.lag.api.LagRequest;
import pool.party.feral.lag.queue.node.api.AbstractLagNode;

public final class AddRequestLagNode extends AbstractLagNode {
    @NotNull
    private final LagRequest request;

    public AddRequestLagNode(@NotNull LagRequest request) {
        this.request = request;
    }

    @NotNull
    public LagRequest getRequest() {
        return this.request;
    }
}
