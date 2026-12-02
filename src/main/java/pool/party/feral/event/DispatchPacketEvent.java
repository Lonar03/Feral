package pool.party.feral.event;

import net.minecraft.network.Connection;
import net.minecraft.network.packet.Packet;
import pool.party.feral.platform.ornithe.ForgeEvents;

public class DispatchPacketEvent extends ForgeEvents.Event {
    private Packet<?> packet;
    private final Connection networkManager;

    public DispatchPacketEvent(Packet<?> packet) {
        this(null, packet);
    }

    public DispatchPacketEvent(Connection networkManager, Packet<?> packet) {
        this.networkManager = networkManager;
        this.packet = packet;
    }

    public Connection getNetworkManager() {
        return this.networkManager;
    }

    public Packet<?> getPacket() {
        return this.packet;
    }
}
