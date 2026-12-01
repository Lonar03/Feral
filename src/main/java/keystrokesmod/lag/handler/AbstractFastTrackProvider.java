package keystrokesmod.lag.handler;

import keystrokesmod.lag.api.EnumLagDirection;
import keystrokesmod.utility.PacketUtils;
import net.minecraft.network.packet.Packet;
import org.jetbrains.annotations.NotNull;

public abstract class AbstractFastTrackProvider {
    public abstract void forPacket(@NotNull Packet<?> var1);

    public void replayNoEvent(Packet<?> packet) {
        PacketUtils.sendPacketNoEvent(packet);
    }

    public boolean canTransformNow() {
        return true;
    }

    public void scheduleDrain() {}

    public void scheduleRelease(Runnable operation) {
        operation.run();
    }

    public void replayPacket(Packet<?> packet, EnumLagDirection direction) {
        if (direction == EnumLagDirection.OUTBOUND) forPacket(packet);
        direction.passThroughChannel(packet);
    }
}
