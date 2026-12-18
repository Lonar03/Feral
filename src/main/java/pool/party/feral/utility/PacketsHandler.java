package pool.party.feral.utility;

import net.minecraft.entity.living.player.PlayerInventory;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.SelectSlotC2SPacket;
import net.minecraft.network.packet.s2c.play.SelectSlotS2CPacket;
import pool.party.feral.event.DispatchPacketEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.platform.ornithe.ForgeEvents;

public class PacketsHandler {
    private volatile int serverSlot = -1;
    private volatile float yaw = Float.NaN, pitch;

    public boolean matches(int slot, float yaw, float pitch) {
        return serverSlot == slot && this.yaw == yaw && this.pitch == pitch;
    }

    @ForgeEvents.SubscribeEvent
    public void onUnload(ForgeEvents.WorldEvent.Unload event) {
        serverSlot = -1;
        yaw = Float.NaN;
    }

    // Send listeners may still cancel or buffer a request. Only count dispatched changes.
    @ForgeEvents.SubscribeEvent
    public void onDispatch(DispatchPacketEvent event) {
        Packet<?> packet = event.getPacket();
        if (packet instanceof SelectSlotC2SPacket) {
            serverSlot = ((SelectSlotC2SPacket) packet).getSlot();
        } else if (packet instanceof PlayerMoveC2SPacket && ((PlayerMoveC2SPacket) packet).hasAngles()) {
            PlayerMoveC2SPacket move = (PlayerMoveC2SPacket) packet;
            yaw = move.getYaw();
            pitch = move.getPitch();
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent e) {
        if (!(e.getPacket() instanceof SelectSlotS2CPacket)) return;
        int slot = ((SelectSlotS2CPacket) e.getPacket()).getSlot();
        if (slot >= 0 && slot < PlayerInventory.getHotbarSize()) serverSlot = slot;
    }
}
