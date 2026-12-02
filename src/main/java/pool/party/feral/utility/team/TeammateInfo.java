package pool.party.feral.utility.team;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.item.ItemStack;

/**
 * Everything TeamHUD knows about one teammate. {@link TeammateTracker} fills these in, TeamHUD only reads them.
 *
 * <p>Add a field here when you want to track something new, then draw it in TeamHUD.
 */
public class TeammateInfo {
    /** Plain player name, no colour codes. Use this to look the player up again. */
    public final String name;

    /** Name as shown in the HUD, may contain colour codes (e.g. the team colour from the tab list). */
    public String displayName;

    public float health = 20.0F;
    public float maxHealth = 20.0F;
    public float absorption;

    /** Armor from helmet [0] to boots [3]. Entries can be null. */
    public final ItemStack[] armor = new ItemStack[4];

    /** Ready-to-draw effect labels such as "Speed II 0:32". */
    public final List<String> effects = new ArrayList<>();

    /** Short text drawn on the right of the name, e.g. "DOWNED" or "No bed". Empty means nothing is drawn. */
    public String status = "";

    /** ARGB colour for {@link #status}. */
    public int statusColor = 0xFFFFFFFF;

    /** False when the player is not loaded (too far away). TeamHUD draws them dimmed. */
    public boolean inRange;

    /** Blocks away from you, or -1 when unknown. */
    public double distance = -1.0;

    /** Last time (System.currentTimeMillis) this player was in the tab list. Used to forget players that left. */
    public long lastSeenMs;

    public TeammateInfo(String name) {
        this.name = name;
        this.displayName = name;
    }

    public float healthRatio() {
        return this.maxHealth <= 0.0F ? 0.0F : Math.max(0.0F, Math.min(1.0F, this.health / this.maxHealth));
    }
}
