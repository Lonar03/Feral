package pool.party.feral.event;

import net.minecraft.network.packet.Packet;
import pool.party.feral.platform.ornithe.ForgeEvents;

public class NoEventPacketEvent extends ForgeEvents.Event {
    private Packet<?> packet;

    public NoEventPacketEvent(Packet<?> packet) {
        this.packet = packet;
    }

    public Packet<?> getPacket() {
        return this.packet;
    }
}
