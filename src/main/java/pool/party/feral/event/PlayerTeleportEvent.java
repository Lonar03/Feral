package pool.party.feral.event;

import net.minecraft.network.packet.s2c.play.PlayerMoveS2CPacket;
import pool.party.feral.platform.ornithe.ForgeEvents;

@ForgeEvents.Cancelable
public class PlayerTeleportEvent extends ForgeEvents.Event {
    public PlayerMoveS2CPacket packet;

    public PlayerTeleportEvent(PlayerMoveS2CPacket packetIn) {
        this.packet = packetIn;
    }

    /** The accepted correction on the client thread, before it moves the player. */
    public static final class Applying extends ForgeEvents.Event {
        public final PlayerMoveS2CPacket packet;
        public final boolean terrainReady;

        public Applying(PlayerMoveS2CPacket packet, boolean terrainReady) {
            this.packet = packet;
            this.terrainReady = terrainReady;
        }
    }
}
