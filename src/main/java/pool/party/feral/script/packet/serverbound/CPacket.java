package pool.party.feral.script.packet.serverbound;

import net.minecraft.network.packet.Packet;
import pool.party.feral.script.ScriptClassNames;

public class CPacket {
    public String name;
    public Packet packet;

    public CPacket(Packet packet) {
        if (packet != null) {
            this.packet = packet;
            this.name = ScriptClassNames.simpleName(packet.getClass());
        }
    }

    public Packet convert() {
        return this.packet;
    }
}
