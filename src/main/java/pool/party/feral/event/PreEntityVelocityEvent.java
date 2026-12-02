package pool.party.feral.event;

import net.minecraft.network.packet.s2c.play.EntityVelocityS2CPacket;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.Cancelable
public class PreEntityVelocityEvent extends ForgeEvents.Event {
    public EntityVelocityS2CPacket packet;

    public PreEntityVelocityEvent(EntityVelocityS2CPacket packet) {
        this.packet = packet;
    }
}
