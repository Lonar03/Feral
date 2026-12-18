// Ported from Miao (com.roxiun.mellow) via Purr, modified for Feral: only the diamond schedule
package pool.party.feral.utility;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Game time from the "Diamond II in 3:21" sidebar line, and how many diamonds each generator made by then. */
public final class BedWarsGenTimer {
    private static final Pattern STAGE = Pattern.compile("^(.*?)\\bin\\s+(\\d{1,2}):(\\d{2})");
    private static final int DIAMOND_II = 360;
    private static final int DIAMOND_III = 1080;

    private BedWarsGenTimer() {}

    /** Seconds since the game started, or -1 when no known event is on the sidebar. */
    public static int elapsedSeconds(List<String> sidebar) {
        for (String raw : sidebar) {
            Matcher matcher = STAGE.matcher(Utils.stripString(raw).trim());
            if (matcher.find()) {
                int scheduled = scheduledSeconds(matcher.group(1).toLowerCase(Locale.ROOT));
                if (scheduled > 0) {
                    return scheduled - Integer.parseInt(matcher.group(2)) * 60 - Integer.parseInt(matcher.group(3));
                }
            }
        }
        return -1;
    }

    private static int scheduledSeconds(String event) {
        boolean third = event.matches(".*\\b(iii|3)\\b.*");
        if (event.contains("diamond")) return third ? DIAMOND_III : DIAMOND_II;
        if (event.contains("emerald")) return third ? 1440 : 720;
        if (event.contains("bed")) return 1800;
        if (event.contains("sudden death")) return 2400;
        return event.contains("game end") ? 3000 : -1;
    }

    /** Diamonds one generator has spawned after this many seconds, ignoring its cap. */
    public static int diamondsSpawned(int elapsed) {
        int count = 0;
        int spawn = 1;
        while (spawn <= elapsed + 1) {
            count++;
            int next = spawn + (spawn >= DIAMOND_III ? 12 : spawn >= DIAMOND_II ? 23 : 30);
            // A tier upgrade spawns one right away and restarts the interval.
            if (spawn < DIAMOND_II && next > DIAMOND_II) {
                next = DIAMOND_II;
            } else if (spawn < DIAMOND_III && next > DIAMOND_III) {
                next = DIAMOND_III;
            }
            spawn = next;
        }
        return count;
    }
}
