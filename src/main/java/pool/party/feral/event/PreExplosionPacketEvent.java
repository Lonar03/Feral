package pool.party.feral.event;

import net.minecraft.network.packet.s2c.play.ExplosionS2CPacket;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.Cancelable
public class PreExplosionPacketEvent extends ForgeEvents.Event {
    public ExplosionS2CPacket packet;

    public PreExplosionPacketEvent(ExplosionS2CPacket packet) {
        this.packet = packet;
    }
}
