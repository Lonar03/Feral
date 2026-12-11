package pool.party.feral.command.impl;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.gui.screen.Screen;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.client.Dial;
import pool.party.feral.utility.DialSlice;

public class DialCommand extends Command {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    public DialCommand() {
        super("dial");
    }

    @Override
    public void execute(CommandInput input) {
        String subCommand =
                input.argumentCount() == 0 ? "" : input.getArgument(0).toLowerCase(Locale.ROOT);
        List<String> slices = new ArrayList<>(ModuleManager.dial.getSlices());
        switch (subCommand) {
            case "add":
                if (slices.size() >= Dial.MAX_SLICES) {
                    this.reply("&cDial is full (" + Dial.MAX_SLICES + " slices). &7Remove one first.");
                } else {
                    this.put(slices, slices.size(), input.joinArguments(1));
                }
                return;
            case "set": {
                int index = this.slot(input, 1, slices);
                if (index >= 0) {
                    slices.remove(index);
                    this.put(slices, index, input.joinArguments(2));
                }
                return;
            }
            case "remove": {
                int index = this.slot(input, 1, slices);
                if (index >= 0) {
                    String removed = slices.remove(index);
                    ModuleManager.dial.setSlices(slices);
                    this.reply("&7Removed &b" + DialSlice.resolve(removed).label() + " &7from Dial.");
                }
                return;
            }
            case "move": {
                int from = this.slot(input, 1, slices);
                int to = from < 0 ? -1 : this.slot(input, 2, slices);
                if (to >= 0) {
                    slices.add(to, slices.remove(from));
                    ModuleManager.dial.setSlices(slices);
                    this.list(slices);
                }
                return;
            }
            case "rename": {
                int index = this.slot(input, 1, slices);
                if (index >= 0) {
                    ModuleManager.dial.setName(slices.get(index), input.joinArguments(2));
                    this.list(slices);
                }
                return;
            }
            case "list":
                this.list(slices);
                return;
            case "export":
                // Goes through the clipboard: 8 slices don't fit in the 100 characters of the chat box
                Screen.setClipboard(this.prefixed("dial import ") + GSON.toJson(exportSlices(slices)));
                this.reply("&7Copied &b" + slices.size() + " &7slices. Load another profile and run &b"
                        + this.prefixed("dial import") + "&7.");
                return;
            case "import":
                this.importSlices(input.argumentCount() > 1 ? input.joinArguments(1) : Screen.getClipboard());
                return;
            default:
                this.help(input);
        }
    }

    private void put(List<String> slices, int index, String target) {
        DialSlice slice = DialSlice.resolve(target);
        if (slice.kind == DialSlice.Kind.MISSING) {
            this.reply("&cCan't link '" + target + "'. &7Use tab to complete names, &b" + this.prefixed("dial")
                    + " &7shows examples. Numbers need a value, like &bReach.Max=3.1&7.");
        } else if (slices.contains(slice.id)) {
            this.reply("&b" + slice.label() + " &7is already in Dial.");
        } else {
            slices.add(index, slice.id);
            ModuleManager.dial.setSlices(slices);
            this.reply("&7Added &b" + slice.label() + " &7to Dial as slice &b" + (index + 1) + "&7.");
            this.warnIfOff();
        }
    }

    /** Slices as ids, or as {"id", "name"} when the user renamed them. */
    private static JsonArray exportSlices(List<String> slices) {
        JsonArray array = new JsonArray();
        for (String id : slices) {
            String name = ModuleManager.dial.getName(id);
            if (name == null) {
                array.add(new JsonPrimitive(id));
            } else {
                JsonObject named = new JsonObject();
                named.addProperty("id", id);
                named.addProperty("name", name);
                array.add(named);
            }
        }
        return array;
    }

    private void importSlices(String text) {
        int start = text == null ? -1 : text.indexOf('[');
        Map<String, String> imported = null;
        if (start >= 0) {
            try {
                imported = readExport(GSON.fromJson(text.substring(start), JsonArray.class));
            } catch (JsonParseException | IllegalStateException | UnsupportedOperationException ignored) {
            }
        }
        if (imported == null) {
            this.reply("&cNo exported Dial found. &7Run &b" + this.prefixed("dial export") + " &7first.");
            return;
        }
        // Empty first, so names from the old slices don't stick to the new ones
        ModuleManager.dial.setSlices(Collections.emptyList());
        ModuleManager.dial.setSlices(new ArrayList<>(imported.keySet()));
        imported.forEach(ModuleManager.dial::setName);
        this.reply("&7Imported &b" + ModuleManager.dial.getSlices().size() + " &7slices.");
        this.list(ModuleManager.dial.getSlices());
        this.warnIfOff();
    }

    /** Slice id -> name (empty for the normal one), in order. */
    private static Map<String, String> readExport(JsonArray array) {
        Map<String, String> imported = new LinkedHashMap<>();
        for (JsonElement element : array) {
            JsonObject named = element.isJsonObject() ? element.getAsJsonObject() : null;
            if (named != null && !(named.has("id") && named.has("name"))) {
                continue;
            }
            String id = named == null ? element.getAsString() : named.get("id").getAsString();
            // Unknown targets are kept (greyed out), the script or profile may come back
            imported.put(
                    DialSlice.resolve(id).id,
                    named == null ? "" : named.get("name").getAsString());
        }
        return imported;
    }

    private void list(List<String> slices) {
        this.reply("&7Dial: &b" + slices.size() + "&7/&b" + Dial.MAX_SLICES + " &7slices, clockwise from the top.");
        for (int i = 0; i < slices.size(); i++) {
            DialSlice slice = DialSlice.resolve(slices.get(i));
            boolean missing = slice.kind == DialSlice.Kind.MISSING;
            String name = ModuleManager.dial.getName(slices.get(i));
            this.reply(" &b" + (i + 1) + " " + (name == null ? "" : "&f" + name + " ") + (missing ? "&8" : "&7")
                    + slice.label() + (missing ? " (not found)" : ""));
        }
    }

    private void warnIfOff() {
        if (!ModuleManager.dial.isEnabled()) {
            this.reply("&7The Dial module is off, turn it on with &b" + this.prefixed("toggle Dial") + "&7.");
        }
        if (!ModuleManager.dial.hasKey()) {
            this.reply("&7No Dial key set yet, set &bKey &7in the Dial module to open it.");
        }
    }

    /** Index of the 1-based slice number in an argument, or -1 (with a reply) when it isn't one. */
    private int slot(CommandInput input, int argument, List<String> slices) {
        Double number = input.getArgument(argument) == null
                ? null
                : CommandValues.parse(input.getArgument(argument), 1, slices.size());
        if (number == null) {
            this.reply("&cNeeds a slice number. &7See &b" + this.prefixed("dial list") + "&7.");
            return -1;
        }
        return number.intValue() - 1;
    }

    private void help(CommandInput input) {
        String dial = " &b" + this.prefixed("dial ");
        this.replyTagged(input, "&7Hold the Dial key, flick the mouse to a slice, release.");
        if (!ModuleManager.dial.hasKey()) {
            this.reply("&7No key yet: set &bKey &7in the Dial module (Client category) first.");
        }
        this.reply("&7In the ClickGUI: right click a setting name (cycle/flip) or value (set it), "
                + "middle click a module. Again to remove.");
        this.reply(dial + "add KillAura &7Toggle a module.");
        this.reply(dial + "add KillAura.Sort mode &7Next mode, or flip an on/off setting.");
        this.reply(dial + "add KillAura.Sort mode=Health &7Set one mode or number.");
        this.reply(dial + "add profile [name] &7Load a profile.");
        this.reply(dial + "add cmd /play bedwars_eight_one &7Any chat message, server or Feral command.");
        this.reply(dial + "add script [script]/[entry] &7An entry from an enabled script.");
        this.reply(dial + "list &7Show slices and their numbers.");
        this.reply(dial + "set [n] [target] &7Replace a slice, same targets as add.");
        this.reply(dial + "remove [n] &7/" + dial + "move [from] [to]");
        this.reply(dial + "rename [n] [name] &7Your own name for a slice, no name = normal again.");
        this.reply("&7Or use &bEdit dial &7in the Dial module to drag, rename and remove slices.");
        this.reply(dial + "export &7/" + dial + "import &7Copy the Dial to another profile (clipboard).");
    }

    @Override
    public List<String> suggest(CommandInput input) {
        if (input.argumentCount() <= 1) {
            return this.filterSuggestions(
                    input, "help", "add", "list", "set", "remove", "move", "rename", "export", "import");
        }
        int target = targetArgument(input);
        return target > 0 && input.argumentCount() > target
                ? DialSlice.suggest(input.joinArguments(target))
                : Collections.emptyList();
    }

    @Override
    public int getSuggestionArgumentStart(CommandInput input) {
        int target = targetArgument(input);
        return target > 0 && input.argumentCount() > target ? target : super.getSuggestionArgumentStart(input);
    }

    /** Argument where the slice target starts, 0 for subcommands without one. */
    private static int targetArgument(CommandInput input) {
        String subCommand = input.getArgument(0);
        return "add".equalsIgnoreCase(subCommand) ? 1 : "set".equalsIgnoreCase(subCommand) ? 2 : 0;
    }
}
