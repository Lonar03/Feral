package pool.party.feral.helper;

import static pool.party.feral.Feral.mc;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Objects;
import net.minecraft.text.Text;
import pool.party.feral.Feral;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.mixin.impl.accessor.IAccessorGuiPlayerTabOverlay;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.HypixelMaps;
import pool.party.feral.utility.Utils;

/**
 * Hypixel location from /locraw, for modules (not scripts). Sends /locraw on every world join on Hypixel, hides the
 * reply and keeps the fields here. If /locraw doesn't answer after 3 tries it falls back to /map (matched against
 * {@link HypixelMaps}, so only the map name is known then). A /locraw you type yourself is read too, but still shown.
 */
public class LocrawHelper {
    private static final long JOIN_DELAY_MS = 250L;
    private static final long HYPIXEL_CHECK_MS = 3000L;
    private static final long RETRY_MS = 1500L;
    private static final int MAX_TRIES = 3;
    private static final long MAP_TIMEOUT_MS = 1000L;

    private static boolean hypixel;
    private static boolean received;
    private static String server;
    private static String gameType;
    private static String mode;
    private static String map;
    private static String lobbyName;
    private static String mapFromCommand;

    private static String buildMap;
    private static int buildRevision = -1, minBuild, maxBuild, spawnY;
    private static boolean bedWars, started, finished, announced, rising, localPractice;
    private static double lastY = Double.POSITIVE_INFINITY;
    private static long sampleAt, respawnUntil;

    private static boolean waitingForJoin;
    private static long joinTime;
    private static boolean locrawPending;
    private static int locrawTries;
    private static long locrawSentAt;
    private static boolean mapPending;
    private static long mapSentAt;

    // ---- getters ----------------------------------------------------------

    /** True once this world was detected as Hypixel (checked for up to 3 s after joining). */
    public static boolean isHypixel() {
        return hypixel;
    }

    /** True once /locraw answered in this world. */
    public static boolean hasLocraw() {
        return received;
    }

    /** E.g. "mini123A", "dynamiclobby12", "limbo". Null until known. */
    public static String getServer() {
        return server;
    }

    /** E.g. "BEDWARS", "SKYWARS", "DUELS", "PROTOTYPE". Null until known (also null after a /map fallback). */
    public static String getGameType() {
        return gameType;
    }

    /** E.g. "BEDWARS_EIGHT_TWO", "LOBBY". Null until known. */
    public static String getMode() {
        return mode;
    }

    /** Map name from /locraw, or from the /map fallback. Null in lobbies and until known. */
    public static String getMap() {
        return map != null ? map : mapFromCommand;
    }

    /** E.g. "bedwarslobby3". Only set in lobbies. */
    public static String getLobbyName() {
        return lobbyName;
    }

    public static boolean isGameType(String type) {
        return gameType != null && gameType.equalsIgnoreCase(type);
    }

    /** True when /locraw said this is a lobby (has a lobbyname, or no map) and /map didn't find a map. */
    public static boolean isLobby() {
        return received && mapFromCommand == null && (lobbyName != null || map == null);
    }

    public static boolean isLimbo() {
        return "limbo".equalsIgnoreCase(server);
    }

    /** Build limits of the current map for the current gametype, or null when unknown. */
    public static HypixelMaps.MapInfo getMapInfo() {
        return HypixelMaps.get(getMap(), gameType);
    }

    /** Bed Wars limits, including manual overrides. Zero means unknown. */
    public static int getMinBuild() {
        return finished ? 0 : minBuild;
    }

    /** Keep practice limits and spawn estimates out of Auto Toss. */
    public static int getRescueMinBuild(int fallbackDrop) {
        if (finished) return 0;
        if (localPractice) return 16;
        if (minBuild > 0) return minBuild;
        return buildMap != null && isGameType("BEDWARS") ? Math.max(0, spawnY - fallbackDrop) : 0;
    }

    public static int getMaxBuild() {
        return maxBuild;
    }

    public static int getRescueMaxBuild() {
        return localPractice ? 40 : maxBuild;
    }

    public static boolean isRising() {
        return rising;
    }

    public static boolean canPlay() {
        return Utils.nullCheck()
                && !finished
                && respawnUntil == 0
                && mc.player.isAlive()
                && mc.getCamera() == mc.player
                && !(bedWars && mc.player.abilities.canFly)
                && mc.interactionManager != null
                && !mc.interactionManager.isSpectator()
                && !mc.player.isSpectator();
    }

    /** True while /locraw or the /map fallback is still waiting for an answer. */
    public static boolean isPending() {
        return waitingForJoin || locrawPending || mapPending;
    }

    // ---- events -----------------------------------------------------------

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.FIRST)
    public void onPlayerTick(PreUpdateEvent event) {
        boolean notify = trackingFalls();
        if (!notify
                && (ModuleManager.bedwars == null || !ModuleManager.bedwars.isEnabled())
                && (ModuleManager.waterHelper == null || !ModuleManager.waterHelper.isEnabled())) return;
        String current =
                hypixel && !isLobby() && !isLimbo() && (gameType == null || isGameType("BEDWARS")) ? getMap() : null;
        if (!Objects.equals(buildMap, current)) {
            // The start message may arrive before the first location response.
            if (buildMap != null) resetBuildLimits();
            buildMap = current;
            if (current != null && antiVoidEnabled()) ModuleManager.antiVoid.resetFallbackDrop();
        }
        if (mc.player == null) return;
        // A pearl can raise the player even while velocity still points down.
        if (mc.player.onGround || mc.player.y != lastY) rising = !mc.player.onGround && mc.player.y > lastY;
        lastY = mc.player.y;
        if (sampleAt != 0 && System.currentTimeMillis() >= sampleAt) {
            spawnY = (int) Math.floor(lastY);
            sampleAt = 0;
        }
        if (current == null) return;
        int revision = HypixelMaps.getRevision();
        if (revision != buildRevision) {
            buildRevision = revision;
            minBuild = Math.max(0, HypixelMaps.getLimit(current, false));
            maxBuild = Math.max(0, HypixelMaps.getLimit(current, true));
        }
        if (notify && !announced && !finished && (gameType != null || minBuild > 0 || maxBuild > 0)) {
            announceLimits();
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldLoad(ForgeEvents.WorldEvent.Load e) {
        resetLocation();
        waitingForJoin = true;
        joinTime = System.currentTimeMillis();
    }

    @ForgeEvents.SubscribeEvent
    public void onDisconnect(ForgeEvents.FMLNetworkEvent.ClientDisconnectionFromServerEvent e) {
        resetLocation();
        hypixel = false;
    }

    @ForgeEvents.SubscribeEvent
    public void onTick(ForgeEvents.TickEvent.ClientTickEvent e) {
        if (e.phase != ForgeEvents.TickEvent.Phase.END || !Utils.nullCheck()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (respawnUntil != 0 && now >= respawnUntil) respawnUntil = 0;

        if (waitingForJoin) {
            if (now - joinTime < JOIN_DELAY_MS) {
                return;
            }
            if (detectHypixel()) {
                hypixel = true;
                waitingForJoin = false;
                locrawPending = true;
                locrawTries = 0;
                sendLocraw(now);
            } else if (now - joinTime >= HYPIXEL_CHECK_MS) {
                waitingForJoin = false;
                hypixel = false;
            }
            return;
        }

        if (locrawPending && now - locrawSentAt >= RETRY_MS) {
            if (locrawTries >= MAX_TRIES) {
                locrawPending = false;
                if (HypixelMaps.isLoaded()) {
                    mapPending = true;
                    mapSentAt = now;
                    Utils.mc.player.sendChat("/map");
                }
            } else {
                sendLocraw(now);
            }
        }

        if (mapPending && now - mapSentAt >= MAP_TIMEOUT_MS) {
            mapPending = false;
        }
    }

    /** Also reads replies a script already hid, those only don't count as the answer to our own /locraw. */
    @ForgeEvents.SubscribeEvent(receiveCanceled = true)
    public void onChat(ForgeEvents.ClientChatReceivedEvent e) {
        if (e.type == 2 || e.message == null) {
            return;
        }
        String plain = Utils.stripColor(e.message.getString()).trim();
        if (plain.equals("Lost Temple practice | Build: 16-40 | Void: 5")
                && mc.getCurrentServerEntry() != null
                && mc.getCurrentServerEntry().ip.matches("(?:localhost|127\\.0\\.0\\.1)(?::\\d+)?")) {
            localPractice = true;
            return;
        }
        if (plain.startsWith("{") && plain.contains("\"server\"")) {
            if (parseLocraw(plain) && locrawPending && !e.isCanceled()) {
                locrawPending = false;
                e.setCanceled(true);
            }
            return;
        }
        readGameMessage(plain);
        if (mapPending && !e.isCanceled()) {
            HypixelMaps.MapInfo info = HypixelMaps.findInText(plain, null);
            if (info != null) {
                mapPending = false;
                mapFromCommand = info.name;
                e.setCanceled(true);
            }
        }
    }

    // ---- internals --------------------------------------------------------

    private static boolean antiVoidEnabled() {
        return ModuleManager.antiVoid != null && ModuleManager.antiVoid.isEnabled();
    }

    private static boolean trackingFalls() {
        return antiVoidEnabled() || ModuleManager.autoToss != null && ModuleManager.autoToss.automatic();
    }

    private static void announceLimits() {
        announced = true;
        int custom = HypixelMaps.getCustomLimit(buildMap, false);
        String status = "map in data";
        if (custom > 0) {
            status = "[map manually set] Y " + custom;
        } else if (minBuild == 0) {
            String prefix = Feral.commandManager == null ? "." : Feral.commandManager.getPrefix();
            status = "map unknown" + (antiVoidEnabled() ? " (going for fallback)" : "") + " or set with " + prefix
                    + "setminbuild [y]";
        }
        Utils.sendRawMessage("&b" + buildMap + " &7| " + status);
    }

    /** Plain system chat and titles. A death is temporary; a match result survives the title fading. */
    public static void readGameMessage(String text) {
        if (text.isEmpty() || text.indexOf(':') >= 0) return;
        boolean start = text.startsWith("Protect your bed and destroy the enemy bed")
                || text.startsWith("Destroy the enemy bed and then eliminate them");
        if (!bedWars && !start && (gameType != null || !Utils.sidebarTitleContainsBedWars())) return;
        bedWars = true;
        start = start || text.equalsIgnoreCase("Game started!");
        if (start) finished = false;
        if (finished) return;
        if (!started && text.startsWith("The game starts in 1 second!")) {
            if (ModuleManager.bedDefense != null) ModuleManager.bedDefense.onGameStart(true);
            return;
        }
        if (start || text.startsWith("You have respawned!") || text.startsWith("RESPAWNED")) {
            respawnUntil = 0;
            if (start && !started) {
                started = true;
                if (ModuleManager.bedDefense != null) ModuleManager.bedDefense.onGameStart(false);
            }
            if (antiVoidEnabled() && spawnY == 0 && sampleAt == 0) sampleAt = System.currentTimeMillis() + 2000;
        } else if (text.startsWith("YOU DIED") || text.startsWith("You will respawn ")) {
            // Fall back to the live player checks if the respawn notice never arrives.
            respawnUntil = System.currentTimeMillis() + 12000;
            sampleAt = 0;
        } else if (text.startsWith("You have been eliminated!")
                || text.endsWith("you are now a spectator.")
                || text.startsWith("1st Killer -")
                || text.startsWith("GAME OVER")
                || text.startsWith("VICTORY")
                || text.startsWith("You have won")
                || text.startsWith("You are the winner")
                || text.endsWith(" won the game!")) {
            finished = true;
            started = false;
            sampleAt = respawnUntil = 0;
        }
    }

    private static void resetBuildLimits() {
        buildMap = null;
        buildRevision = -1;
        minBuild = maxBuild = spawnY = 0;
        started = finished = announced = rising = localPractice = false;
        lastY = Double.POSITIVE_INFINITY;
        sampleAt = respawnUntil = 0;
    }

    private static void sendLocraw(long now) {
        locrawTries++;
        locrawSentAt = now;
        Utils.mc.player.sendChat("/locraw");
    }

    private static boolean parseLocraw(String json) {
        JsonObject root;
        try {
            JsonElement element = new JsonParser().parse(json);
            if (!element.isJsonObject()) {
                return false;
            }
            root = element.getAsJsonObject();
        } catch (Exception ex) {
            return false;
        }
        server = field(root, "server");
        gameType = field(root, "gametype");
        mode = field(root, "mode");
        map = field(root, "map");
        lobbyName = field(root, "lobbyname");
        mapFromCommand = null;
        received = true;
        bedWars = isGameType("BEDWARS") && !isLobby();
        return true;
    }

    private static String field(JsonObject root, String key) {
        if (!root.has(key) || !root.get(key).isJsonPrimitive()) {
            return null;
        }
        String value = root.get(key).getAsString();
        return value == null || value.isEmpty() ? null : value;
    }

    private static boolean detectHypixel() {
        if (Utils.isHypixel()) {
            return true;
        }
        for (String line : Utils.getSidebarLines()) {
            if (line != null && Utils.stripString(line).toLowerCase().contains("hypixel")) {
                return true;
            }
        }
        if (Utils.mc.gui == null || Utils.mc.gui.getPlayerTabOverlay() == null) {
            return false;
        }
        IAccessorGuiPlayerTabOverlay tab = (IAccessorGuiPlayerTabOverlay) Utils.mc.gui.getPlayerTabOverlay();
        return containsHypixel(tab.getHeader()) || containsHypixel(tab.getFooter());
    }

    private static boolean containsHypixel(Text text) {
        return text != null && Utils.stripColor(text.getString()).toLowerCase().contains("hypixel");
    }

    private static void resetLocation() {
        resetBuildLimits();
        bedWars = false;
        received = false;
        server = null;
        gameType = null;
        mode = null;
        map = null;
        lobbyName = null;
        mapFromCommand = null;
        waitingForJoin = false;
        locrawPending = false;
        locrawTries = 0;
        locrawSentAt = 0L;
        mapPending = false;
        mapSentAt = 0L;
    }
}
