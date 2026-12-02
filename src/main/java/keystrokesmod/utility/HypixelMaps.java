package keystrokesmod.utility;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import keystrokesmod.platform.ornithe.ForgeEvents;
import net.minecraft.client.Minecraft;

/**
 * Hypixel map build limits (min/max build height, build radius) from Polyfrost's HLM data. A copy is bundled in the
 * jar (refresh it with extras/tools/update_maps.py); a newer one downloaded later is kept in keystrokes/. On launch,
 * when our copy is over 6 months old (counted from the newer of Polyfrost's Last-Modified date and the last time
 * Polyfrost confirmed it's current), one If-None-Match request checks for a new version. Settings > "Reload map data"
 * does the same check on demand. Use together with {@link keystrokesmod.helper.LocrawHelper}.
 */
public class HypixelMaps {
    private static final String URL = "https://data.polyfrost.org/hlm/trans-rights-are-human-rights.json";
    private static final String BUNDLED = "/assets/feral/hypixel_maps.json";
    /** Meowtils' Bed Wars height table, trimmed to the maps Polyfrost doesn't have (or has without a max height). */
    private static final String BEDWARS_FALLBACK = "/assets/feral/bedwars_map_heights.json";

    private static volatile Map<String, Integer> bedWarsFallback;
    private static final File CACHE =
            new File(new File(Minecraft.getInstance().gameDir, "keystrokes"), "hypixel_maps.json");
    private static final long MAX_AGE_MS = 183L * 24L * 60L * 60L * 1000L;

    private static volatile DataFile current = new DataFile("", 0L, 0L, new JsonArray());
    private static final AtomicBoolean checking = new AtomicBoolean();
    private static final Queue<String> messages = new ConcurrentLinkedQueue<>();
    private static volatile String joinMessage;

    public static final class MapInfo {
        /** Map name as Hypixel shows it, e.g. "Lighthouse". */
        public final String name;
        /** Upper-case gametype ("BEDWARS"), or "" when the data has none. */
        public final String gameType;
        /** -1 when unknown. */
        public final int minBuild;
        /** -1 when unknown. */
        public final int maxBuild;
        /** -1 when unknown. */
        public final int buildRadius;

        MapInfo(String name, String gameType, int minBuild, int maxBuild, int buildRadius) {
            this.name = name;
            this.gameType = gameType;
            this.minBuild = minBuild;
            this.maxBuild = maxBuild;
            this.buildRadius = buildRadius;
        }
    }

    private static final class DataFile {
        final String etag;
        final long lastModified;
        final long checked;
        final JsonArray raw;
        final List<MapInfo> maps;

        DataFile(String etag, long lastModified, long checked, JsonArray raw) {
            this.etag = etag == null ? "" : etag;
            this.lastModified = lastModified;
            this.checked = checked;
            this.raw = raw;
            this.maps = Collections.unmodifiableList(parseMaps(raw));
        }

        DataFile withChecked(long time) {
            return new DataFile(this.etag, this.lastModified, time, this.raw);
        }
    }

    private enum Outcome {
        UP_TO_DATE,
        UPDATED,
        FAILED
    }

    private static final class Result {
        final Outcome outcome;
        final String message;

        Result(Outcome outcome, String message) {
            this.outcome = outcome;
            this.message = message;
        }
    }

    // ---- public API -------------------------------------------------------

    public static boolean isLoaded() {
        return !current.maps.isEmpty();
    }

    /** Loads the newest local copy (bundled or cached), then checks Polyfrost in the background if it's old. */
    public static void init() {
        DataFile bundled = loadBundled();
        DataFile cached = loadFile(CACHE);
        if (cached != null && (bundled == null || cached.lastModified >= bundled.lastModified)) {
            current = cached;
        } else if (bundled != null) {
            current = bundled;
        }

        DataFile data = current;
        long age = System.currentTimeMillis() - Math.max(data.lastModified, data.checked);
        if ((data.maps.isEmpty() || age > MAX_AGE_MS) && checking.compareAndSet(false, true)) {
            startThread(() -> {
                Result result = check();
                if (result.outcome == Outcome.UPDATED) {
                    joinMessage = result.message;
                }
            });
        }
    }

    /** Settings button: always checks Polyfrost, and always reports back in chat. */
    public static void reloadFromSettings() {
        if (!checking.compareAndSet(false, true)) {
            Utils.sendMessage("&7Already checking Polyfrost for new map data, wait a moment.");
            return;
        }
        Utils.sendMessage("&7Checking Polyfrost for new Hypixel map data...");
        startThread(() -> messages.add(check().message));
    }

    /**
     * Looks a map up by name (case-insensitive). Prefers an entry of {@code gameType}, then one without a gametype;
     * with a null {@code gameType} any entry matches.
     */
    public static MapInfo get(String mapName, String gameType) {
        if (mapName == null) {
            return null;
        }
        String name = mapName.trim();
        if (name.isEmpty()) {
            return null;
        }
        MapInfo noType = null;
        MapInfo any = null;
        for (MapInfo info : current.maps) {
            if (!info.name.equalsIgnoreCase(name)) {
                continue;
            }
            if (gameType != null && info.gameType.equalsIgnoreCase(gameType)) {
                return info;
            }
            if (noType == null && info.gameType.isEmpty()) {
                noType = info;
            }
            if (any == null) {
                any = info;
            }
        }
        return noType != null ? noType : gameType == null ? any : null;
    }

    /**
     * Max build height of a map: Polyfrost's data first, then (for Bed Wars) the bundled fallback table. -1 when
     * unknown.
     */
    public static int maxBuild(String mapName, String gameType) {
        MapInfo info = get(mapName, gameType);
        if (info != null && info.maxBuild > 0) {
            return info.maxBuild;
        }

        if (mapName == null || gameType == null || !gameType.equalsIgnoreCase("BEDWARS")) {
            return -1;
        }

        Integer height = bedWarsFallback().get(mapName.trim().toLowerCase(Locale.ROOT));
        return height != null ? height : -1;
    }

    private static Map<String, Integer> bedWarsFallback() {
        Map<String, Integer> heights = bedWarsFallback;
        if (heights != null) {
            return heights;
        }

        heights = new HashMap<>();
        try (InputStream stream = HypixelMaps.class.getResourceAsStream(BEDWARS_FALLBACK)) {
            if (stream != null) {
                JsonElement root = new JsonParser().parse(new InputStreamReader(stream, StandardCharsets.UTF_8));
                if (root.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> entry :
                            root.getAsJsonObject().entrySet()) {
                        heights.put(
                                entry.getKey().toLowerCase(Locale.ROOT),
                                entry.getValue().getAsInt());
                    }
                }
            }
        } catch (Exception ignored) {
        }

        bedWarsFallback = heights;
        return heights;
    }

    /** Longest known map name that appears as a whole word in {@code text}, or null. */
    public static MapInfo findInText(String text, String gameType) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        String best = null;
        for (MapInfo info : current.maps) {
            String key = info.name.toLowerCase(Locale.ROOT);
            if (best != null && key.length() <= best.length()) {
                continue;
            }
            int idx = lower.indexOf(key);
            if (idx < 0) {
                continue;
            }
            int before = idx - 1;
            int after = idx + key.length();
            if (before >= 0 && Character.isLetterOrDigit(lower.charAt(before))) {
                continue;
            }
            if (after < lower.length() && Character.isLetterOrDigit(lower.charAt(after))) {
                continue;
            }
            best = info.name;
        }
        return best == null ? null : get(best, gameType);
    }

    /** Sends the queued results in chat, on the main thread, once you're in a world. */
    @ForgeEvents.SubscribeEvent
    public void onTick(ForgeEvents.TickEvent.ClientTickEvent e) {
        if (e.phase != ForgeEvents.TickEvent.Phase.END || !Utils.nullCheck()) {
            return;
        }
        String message;
        while ((message = messages.poll()) != null) {
            Utils.sendMessage(message);
        }
        if (joinMessage != null) {
            Utils.sendMessage(joinMessage);
            joinMessage = null;
        }
    }

    // ---- checking ---------------------------------------------------------

    private static void startThread(Runnable task) {
        Thread thread = new Thread(
                () -> {
                    try {
                        task.run();
                    } finally {
                        checking.set(false);
                    }
                },
                "Feral-HypixelMaps");
        thread.setDaemon(true);
        thread.start();
    }

    private static Result check() {
        DataFile old = current;
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(URL).openConnection();
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(10000);
            connection.setRequestProperty("User-Agent", "Feral");
            if (!old.etag.isEmpty() && !old.maps.isEmpty()) {
                connection.setRequestProperty("If-None-Match", old.etag);
            }
            int code = connection.getResponseCode();
            long now = System.currentTimeMillis();

            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                DataFile confirmed = old.withChecked(now);
                current = confirmed;
                save(confirmed);
                return new Result(
                        Outcome.UP_TO_DATE,
                        "&7Hypixel map data is up to date (&b" + old.maps.size() + " &7maps, last changed by"
                                + " Polyfrost on &b" + formatDate(old.lastModified) + "&7).");
            }
            if (code != HttpURLConnection.HTTP_OK) {
                return new Result(
                        Outcome.FAILED, "&cPolyfrost answered with HTTP " + code + ", kept the current map data.");
            }

            JsonArray raw;
            try (Reader reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                JsonElement root = new JsonParser().parse(reader);
                raw = root.isJsonArray() ? root.getAsJsonArray() : null;
            } catch (Exception ex) {
                raw = null;
            }
            DataFile fresh = raw == null
                    ? null
                    : new DataFile(connection.getHeaderField("ETag"), connection.getLastModified(), now, raw);
            if (fresh == null || fresh.maps.isEmpty()) {
                return new Result(
                        Outcome.FAILED, "&cPolyfrost sent map data Feral couldn't read, kept the current map data.");
            }

            current = fresh;
            boolean saved = save(fresh);
            if (fresh.raw.equals(old.raw)) {
                return new Result(
                        Outcome.UP_TO_DATE, "&7Hypixel map data is up to date (&b" + fresh.maps.size() + " &7maps).");
            }
            return new Result(Outcome.UPDATED, describeUpdate(old, fresh, saved));
        } catch (Exception ex) {
            return new Result(
                    Outcome.FAILED,
                    "&cCouldn't reach Polyfrost (" + ex.getClass().getSimpleName() + "), kept the current map data.");
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static String describeUpdate(DataFile old, DataFile fresh, boolean saved) {
        Set<String> oldNames = names(old);
        Set<String> newNames = names(fresh);
        List<String> added = new ArrayList<>();
        for (MapInfo info : fresh.maps) {
            if (!oldNames.contains(info.name.toLowerCase(Locale.ROOT)) && !added.contains(info.name)) {
                added.add(info.name);
            }
        }
        int removed = 0;
        for (String name : oldNames) {
            if (!newNames.contains(name)) {
                removed++;
            }
        }

        StringBuilder message = new StringBuilder("&aHypixel map data updated: &b" + fresh.maps.size() + " &amaps");
        if (!added.isEmpty()) {
            message.append(", &b").append(added.size()).append(" &anew");
            if (added.size() <= 5) {
                message.append(" (&b").append(String.join("&a, &b", added)).append("&a)");
            }
        }
        if (removed > 0) {
            message.append(", &b").append(removed).append(" &aremoved");
        }
        if (added.isEmpty() && removed == 0) {
            message.append(" (build limits changed)");
        }
        message.append('.');
        if (!saved) {
            message.append(" &cCouldn't save it, so it's only used until you restart.");
        }
        return message.toString();
    }

    private static Set<String> names(DataFile data) {
        Set<String> names = new HashSet<>();
        for (MapInfo info : data.maps) {
            names.add(info.name.toLowerCase(Locale.ROOT));
        }
        return names;
    }

    private static String formatDate(long time) {
        return time <= 0L
                ? "an unknown date"
                : new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(new Date(time));
    }

    // ---- files ------------------------------------------------------------

    private static DataFile loadBundled() {
        try (InputStream stream = HypixelMaps.class.getResourceAsStream(BUNDLED)) {
            return stream == null ? null : read(new InputStreamReader(stream, StandardCharsets.UTF_8));
        } catch (Exception ex) {
            return null;
        }
    }

    private static DataFile loadFile(File file) {
        if (!file.isFile()) {
            return null;
        }
        try (Reader reader = new InputStreamReader(Files.newInputStream(file.toPath()), StandardCharsets.UTF_8)) {
            return read(reader);
        } catch (Exception ex) {
            return null;
        }
    }

    private static DataFile read(Reader reader) {
        JsonElement element = new JsonParser().parse(reader);
        if (!element.isJsonObject()) {
            return null;
        }
        JsonObject root = element.getAsJsonObject();
        if (!root.has("maps") || !root.get("maps").isJsonArray()) {
            return null;
        }
        DataFile data = new DataFile(
                root.has("etag") ? root.get("etag").getAsString() : "",
                root.has("lastModified") ? root.get("lastModified").getAsLong() : 0L,
                root.has("checked") ? root.get("checked").getAsLong() : 0L,
                root.getAsJsonArray("maps"));
        return data.maps.isEmpty() ? null : data;
    }

    private static boolean save(DataFile data) {
        try {
            JsonObject root = new JsonObject();
            root.addProperty("etag", data.etag);
            root.addProperty("lastModified", data.lastModified);
            root.addProperty("checked", data.checked);
            root.add("maps", data.raw);
            File dir = CACHE.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return false;
            }
            File temp = new File(dir, CACHE.getName() + ".tmp");
            Files.write(temp.toPath(), new Gson().toJson(root).getBytes(StandardCharsets.UTF_8));
            Files.move(temp.toPath(), CACHE.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private static List<MapInfo> parseMaps(JsonArray entries) {
        List<MapInfo> result = new ArrayList<>();
        for (JsonElement element : entries) {
            try {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject entry = element.getAsJsonObject();
                if (!entry.has("name")) {
                    continue;
                }
                String name = entry.get("name").getAsString().trim();
                if (name.isEmpty()) {
                    continue;
                }
                String gameType = entry.has("gameType")
                        ? entry.get("gameType").getAsString().toUpperCase(Locale.ROOT)
                        : "";
                result.add(new MapInfo(
                        name,
                        gameType,
                        intField(entry, "minBuild"),
                        intField(entry, "maxBuild"),
                        intField(entry, "buildRadius")));
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    private static int intField(JsonObject entry, String key) {
        return entry.has(key) && entry.get(key).isJsonPrimitive()
                ? entry.get(key).getAsInt()
                : -1;
    }
}
