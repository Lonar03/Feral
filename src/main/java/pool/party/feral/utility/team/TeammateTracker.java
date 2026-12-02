package pool.party.feral.utility.team;

import static pool.party.feral.Feral.mc;

import java.util.*;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.entity.living.effect.StatusEffectInstance;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.locale.I18n;
import net.minecraft.text.StringUtils;
import net.minecraft.world.World;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.utility.Utils;

/**
 * Collects information about your teammates once per tick. TeamHUD calls {@link #update} and draws whatever ends up in
 * {@link #getTeammates()}.
 *
 * <p>Starts from the tab list (everyone in the game), reads the player entity for teammates that are loaded, and
 * remembers the last known info of the rest in {@link #lastKnown}. Statuses come from the sidebar.
 *
 * <p>Things to know about what the client can see on Hypixel:
 *
 * <ul>
 *   <li>Other players only exist as entities within render distance. Out of range, you only have the tab list and
 *       the scoreboard.
 *   <li>Health of other players comes from entity data. It's usually right, but the server can choose not to send
 *       it. Bed Wars also shows health under names (the "below name" scoreboard objective), which is another source.
 *   <li>Armor is sent to everyone (it's needed to render the player), so it works within render distance.
 *   <li>Potion effects of other players are NOT sent, only your own. For teammates you can only guess from
 *       particles or from chat messages.
 * </ul>
 */
public class TeammateTracker {
    /** How long a teammate stays on the HUD after leaving the tab list (e.g. while respawning in Bed Wars). */
    private static final long FORGET_AFTER_MS = 15_000L;

    /**
     * Every teammate we've seen this game, by name. Unlike {@link #teammates} this is NOT cleared every tick, so when
     * a player goes out of range or disappears from the tab list we still have their last health and armor.
     */
    private final Map<String, TeammateInfo> lastKnown = new HashMap<>();

    /** What the HUD draws. Rebuilt from {@link #lastKnown} every tick. */
    private final List<TeammateInfo> teammates = new ArrayList<>();

    /** The world we were in last tick. A different world means a new game or lobby, so we forget everyone. */
    private World lastWorld;

    /** The teammates found by the last {@link #update}. Don't modify the list. */
    public List<TeammateInfo> getTeammates() {
        return Collections.unmodifiableList(this.teammates);
    }

    /** Called every tick by TeamHUD. */
    public void update(boolean includeSelf) {
        this.teammates.clear();

        // Lobbies have no teams, so every player would match. Also wait for /locraw right after joining (or, off
        // Hypixel, for the ~3 s Hypixel check), otherwise the lobby shows up for a few seconds before it's known.
        if (LocrawHelper.isLobby()
                || LocrawHelper.isLimbo()
                || (LocrawHelper.isPending() && !LocrawHelper.hasLocraw())) {
            this.lastKnown.clear();
            return;
        }

        if (!Utils.nullCheck()) {
            return;
        }

        if (mc.world != this.lastWorld) {
            this.lastKnown.clear();
            this.lastWorld = mc.world;
        }

        long now = System.currentTimeMillis();
        List<String> sideBar = new ArrayList<>();
        for (String string : Utils.getSidebarLines()) {
            sideBar.add(StringUtils.stripFormatting(string));
        }

        Boolean bed = null;
        for (String line : sideBar) {
            // Bed Wars: your team's line looks like "R Red: ✓ YOU" while the bed is alive (✓ is U+2713). Without a bed
            // it shows how many players your team has left instead, e.g. "R Red: 1 YOU". Lines without "YOU" (every
            // other mode) leave bed at null.
            if (line.contains("YOU")) {
                bed = line.contains("\u2713");
            }
        }

        for (PlayerInfo entry : mc.getNetworkHandler().getOnlinePlayers()) {
            String name = entry.getProfile().getName();

            PlayerEntity player = this.findLoadedPlayer(name);

            boolean teammate = player != null ? this.isTeammate(player) : this.isTeammate(entry);
            if (!teammate) continue;

            if (player == mc.player && !includeSelf) {
                continue;
            }

            TeammateInfo info = this.lastKnown.computeIfAbsent(name, TeammateInfo::new);
            info.lastSeenMs = now;
            this.resetPerTickFields(info);

            if (player == mc.player) {
                readOwnEffects(info);

                if (bed != null) {
                    info.status = bed ? "Bed" : "No Bed";
                    info.statusColor = bed ? 0xFF55FF55 : 0xFFFF5555;
                }
            }

            for (String line : sideBar) {
                if (!line.startsWith(name + ":")) continue;

                // Lonar03: 30,503 (normal sidebar in zombies)
                String state = line.substring(name.length() + 1).toLowerCase();

                if (state.contains("revive")) { // Tnop: REVIVE
                    info.status = "REVIVE";
                    info.statusColor = 0xFFFFFF55;
                }
                if (state.contains("dead")) { // Lonar03: DEAD
                    info.status = "DEAD";
                    info.statusColor = 0xFFFF5555;
                }
            }

            if (player != null) {
                this.readAndStoreEntityData(info, player); // in range: health, armor, distance
            }
            // else: far away, info still holds what we saw last time and inRange stays false
        }

        // Everyone we remember goes on the HUD: players in the tab list this tick, plus players that left it less
        // than FORGET_AFTER_MS ago. removeIf drops the ones that have been gone too long.
        this.lastKnown.values().removeIf(info -> now - info.lastSeenMs > FORGET_AFTER_MS);
        for (TeammateInfo info : this.lastKnown.values()) {
            if (info.lastSeenMs != now) {
                this.resetPerTickFields(info);
                info.status = "Gone";
                info.statusColor = 0xFFAAAAAA;
            }
            this.teammates.add(info);
        }

        // Sorted so the cards don't jump around.
        this.teammates.sort(Comparator.comparing(n -> n.name));
    }

    /** Whether a loaded player is on your team. Change this if a mode needs a different check. */
    private boolean isTeammate(PlayerEntity player) {
        // isInTabList skips Hypixel's NPCs and watchdog bots, which also show up as players.
        return Utils.isInTabList(player) && Utils.isTeammate(player);
    }

    private boolean isTeammate(PlayerInfo player) {
        return player.getTeam() == mc.player.getScoreboardTeam();
    }

    /** Clears everything that has to be worked out again each tick. Health and armor are kept on purpose. */
    private void resetPerTickFields(TeammateInfo info) {
        info.inRange = false;
        info.distance = -1.0;
        info.status = "";
        info.statusColor = 0xFFFFFFFF;
        info.effects.clear();
    }

    private PlayerEntity findLoadedPlayer(String name) {
        for (PlayerEntity player : mc.world.players) {
            if (player.getName().equals(name)) return player;
        }
        return null;
    }

    /** Copies what the player entity tells us. */
    private void readAndStoreEntityData(TeammateInfo info, PlayerEntity player) {
        info.displayName = player.getDisplayName().getFormattedString();
        info.health = player.getHealth();
        info.maxHealth = player.getMaxHealth();
        info.absorption = player.getAbsorption();
        info.inRange = true;
        info.distance = player == mc.player ? 0.0 : mc.player.distanceTo(player);
        // getEquipment: 0 = held item, 1 = boots, 2 = leggings, 3 = chestplate, 4 = helmet.
        for (int i = 0; i < 4; i++) {
            info.armor[i] = player.getEquipment(4 - i);
        }
    }

    /** Your own effects are the only ones the client knows. */
    private void readOwnEffects(TeammateInfo info) {
        for (StatusEffectInstance effect : mc.player.getStatusEffects()) {
            String label = I18n.translate(effect.getName());
            if (effect.getAmplifier() > 0) {
                label += " " + (effect.getAmplifier() + 1);
            }
            int seconds = effect.getDuration() / 20;
            if (effect.getDuration() < 32000) {
                label += String.format(" %d:%02d", seconds / 60, seconds % 60);
            }
            info.effects.add(label);
        }
    }
}
