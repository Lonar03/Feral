package pool.party.feral.helper;

import net.minecraft.network.Connection;
import net.minecraft.network.packet.c2s.play.ChatMessageC2SPacket;
import net.minecraft.network.packet.s2c.play.ChatMessageS2CPacket;
import net.minecraft.text.Text;
import pool.party.feral.event.DispatchPacketEvent;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

/** Shares one command round trip between .ping and automatic latency checks. */
public class PingHelper {
    private static final String COMMAND = "/...";
    private static final long TIMEOUT = 3_000_000_000L;
    private static final long REFRESH = 60_000_000_000L;
    private static final long MAX_AGE = 2 * REFRESH;
    private static volatile Probe pending;
    private static Connection connection;
    private static long lastRequest, lastSample;
    private static int pingMs, timeouts;

    private static final class Probe {
        final Connection connection;
        volatile long dispatched;
        long received;
        volatile Text reply;
        boolean announce;

        Probe(Connection connection, boolean announce) {
            this.connection = connection;
            this.announce = announce;
        }
    }

    public static double recentPingOr(double fallbackMs) {
        if (pingMs == 0 || System.nanoTime() - lastSample >= MAX_AGE || connection != currentConnection()) {
            return fallbackMs;
        }
        return pingMs;
    }

    public static void refreshIfNeeded() {
        request(false);
    }

    /** Let callers skip inventory searches while an automatic probe would be ignored. */
    public static boolean canRefresh() {
        Connection current = currentConnection();
        return current != null && (current != connection || pending == null && !throttled(System.nanoTime()));
    }

    private static boolean throttled(long now) {
        return timeouts >= 2 || lastRequest != 0 && now - lastRequest < REFRESH;
    }

    public static void checkPing() {
        request(true);
    }

    private static void request(boolean manual) {
        Connection current = currentConnection();
        if (current == null || !Utils.nullCheck()) return;
        if (current != connection) {
            reset();
            connection = current;
        }
        if (pending != null) {
            if (manual) {
                Utils.sendMessage(pending.announce ? "&7Please wait before checking again." : "&7Checking ping...");
                pending.announce = true;
            }
            return;
        }

        long now = System.nanoTime();
        // Stop probing unsupported servers. A successful manual check re-enables refreshes.
        if (!manual && throttled(now)) return;
        if (manual) Utils.sendMessage("&7Checking ping...");
        lastRequest = now;
        pending = new Probe(current, manual);
        Utils.mc.player.sendChat(COMMAND);
    }

    private static Connection currentConnection() {
        return Utils.mc.getNetworkHandler() == null
                ? null
                : Utils.mc.getNetworkHandler().getConnection();
    }

    // Measure at packet dispatch and arrival, excluding client queue/frame delays.
    @ForgeEvents.SubscribeEvent
    public void onDispatch(DispatchPacketEvent event) {
        Probe probe = pending;
        if (probe != null
                && probe.dispatched == 0
                && probe.connection == event.getNetworkManager()
                && event.getPacket() instanceof ChatMessageC2SPacket
                && COMMAND.equals(((ChatMessageC2SPacket) event.getPacket()).getMessage())) {
            probe.dispatched = System.nanoTime();
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.FIRST)
    public void onReceive(ReceivePacketEvent event) {
        Probe probe = pending;
        if (probe == null
                || probe.dispatched == 0
                || probe.reply != null
                || !(event.getPacket() instanceof ChatMessageS2CPacket)) return;
        long now = System.nanoTime();
        ChatMessageS2CPacket packet = (ChatMessageS2CPacket) event.getPacket();
        if (now - probe.dispatched >= TIMEOUT || packet.getType() == 2 || packet.getMessage() == null) return;
        String text = Utils.stripColor(packet.getMessage().getString()).trim();
        if (!text.startsWith("Unknown command") && !text.startsWith("Unknown or incomplete command")) return;
        probe.received = now;
        probe.reply = packet.getMessage();
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.FIRST, receiveCanceled = true)
    public void onChat(ForgeEvents.ClientChatReceivedEvent event) {
        Probe probe = pending;
        if (probe == null
                || probe.reply == null
                || probe.reply != event.message
                || probe.connection != currentConnection()) return;
        event.setCanceled(true);
        pending = null;
        timeouts = 0;
        long elapsed = probe.received - probe.dispatched;
        int sample = Math.max(1, (int) Math.round(elapsed / 1_000_000.0));
        if (sample <= 1000) {
            pingMs = sample;
            lastSample = probe.received;
        }
        if (probe.announce) Utils.sendMessage("&7Your ping: &b" + sample + "&7ms.");
    }

    @ForgeEvents.SubscribeEvent
    public void onTick(GameTickEvent event) {
        Probe probe = pending;
        if (probe == null || System.nanoTime() - lastRequest < TIMEOUT) return;
        pending = null;
        timeouts++;
        if (probe.announce && Utils.nullCheck()) Utils.sendMessage("&7Ping check timed out.");
    }

    @ForgeEvents.SubscribeEvent
    public void onDisconnect(ForgeEvents.FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        reset();
    }

    public static void reset() {
        pending = null;
        connection = null;
        lastRequest = lastSample = 0;
        pingMs = timeouts = 0;
    }
}
