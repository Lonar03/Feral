package pool.party.feral.script.packet.clientbound;

import net.minecraft.network.packet.Packet;
import pool.party.feral.script.ScriptClassNames;

public class SPacket {
    public String name;
    public Packet packet;

    public SPacket(Packet packet) {
        this.packet = packet;
        this.name = ScriptClassNames.simpleName(packet.getClass());
    }
}
