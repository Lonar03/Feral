package pool.party.feral.command.impl;

import java.util.List;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.utility.HypixelMaps;

/**
 * .setminbuild / .setmaxbuild: saves your own build limit for the Bed Wars map you're on (name from /locraw), on top of
 * the map data Feral already has.
 */
public class SetBuildLimit extends Command {
    private final boolean max;

    public SetBuildLimit(boolean max) {
        super(
                max ? "setmaxbuild" : "setminbuild",
                max
                        ? new String[] {"setmaxbuild", "setmaxbuildheight", "maxbuild"}
                        : new String[] {"setminbuild", "setminbuildheight", "minbuild"});
        this.max = max;
    }

    @Override
    public void execute(CommandInput input) {
        String argument = input.argumentCount() == 1 ? input.getArgument(0) : "";
        if (argument.equalsIgnoreCase("list")) {
            this.list();
            return;
        }

        String map = LocrawHelper.getMap();
        if (map == null || !LocrawHelper.isGameType("BEDWARS")) {
            this.replyWithHeader("&cNo Bed Wars map detected. &7If you're in a game, type &b/locraw &7and try again.");
            return;
        }

        if (input.argumentCount() == 0) {
            this.replyWithHeader("&b" + map + "&7: " + describe(map, this.max));
            this.usage();
        } else if (argument.equalsIgnoreCase("reset")) {
            if (HypixelMaps.getCustomLimit(map, this.max) <= 0) {
                this.replyWithHeader("&7You have no " + limitName(this.max) + " saved for &b" + map + "&7.");
                return;
            }
            this.save(map, -1);
        } else {
            int height;
            try {
                height = Integer.parseInt(argument);
            } catch (NumberFormatException ex) {
                this.usage();
                return;
            }
            if (height < 1 || height > 255) {
                this.replyWithHeader("&cInvalid height. &7[1 - 255]");
                return;
            }
            int other = HypixelMaps.getLimit(map, !this.max);
            if (other > 0 && (this.max ? height <= other : height >= other)) {
                this.replyWithHeader("&cThe " + limitName(this.max) + " has to be " + (this.max ? "above" : "below")
                        + " the " + limitName(!this.max) + " (" + other + ").");
                return;
            }
            this.save(map, height);
        }
    }

    private void save(String map, int height) {
        boolean saved = HypixelMaps.setCustomLimit(map, this.max, height);
        this.replyWithHeader((height > 0 ? "" : "&7Removed yours. ") + "&b" + map + "&7: " + describe(map, this.max));
        if (!saved) {
            this.replyWithHeader("&cCouldn't save the file, so this only lasts until you restart.");
        }
    }

    /** Both commands list the same: every map you saved something for, with both limits. */
    private void list() {
        List<String> maps = HypixelMaps.getCustomMaps();
        if (maps.isEmpty()) {
            this.replyWithHeader("&7You have no build limits saved.");
            return;
        }
        for (String map : maps) {
            this.reply("&b" + map + "&7: " + describe(map, false) + "&7, " + describe(map, true));
        }
    }

    /** "min build 63 (yours, map data: 65)", or "min build 65" when you didn't set one. */
    private static String describe(String map, boolean max) {
        int custom = HypixelMaps.getCustomLimit(map, max);
        int data = HypixelMaps.getDataLimit(map, max);
        String known = data > 0 ? "&b" + data : "&cunknown";
        return "&7" + limitName(max) + " "
                + (custom > 0 ? "&b" + custom + " &7(yours, map data: " + known + "&7)" : known);
    }

    private static String limitName(boolean max) {
        return max ? "max build" : "min build";
    }

    private void usage() {
        this.replyWithHeader("&7Usage: &b" + this.prefixed(this.getName() + " [y/reset/list]")
                + (this.max ? " &7(y = your Y while standing on the highest block you can place)" : ""));
    }

    @Override
    public List<String> suggest(CommandInput input) {
        return input.argumentCount() <= 1 ? this.filterSuggestions(input, "reset", "list") : super.suggest(input);
    }
}
