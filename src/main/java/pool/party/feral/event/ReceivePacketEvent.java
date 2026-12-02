package pool.party.feral.event;

import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.InventoryMenuContentS2CPacket;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.Cancelable
public class ReceivePacketEvent extends ForgeEvents.Event {
    private Packet<?> packet;

    public ReceivePacketEvent(Packet<?> packet) {
        this.packet = packet;
    }

    public Packet<?> getPacket() {
        return this.packet;
    }

    /** The local inventory is now updated with the accepted window contents. */
    public static final class InventoryApplied extends ForgeEvents.Event {
        public final InventoryMenuContentS2CPacket packet;

        public InventoryApplied(InventoryMenuContentS2CPacket packet) {
            this.packet = packet;
        }
    }
}
