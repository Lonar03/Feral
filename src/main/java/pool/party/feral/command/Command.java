package pool.party.feral.command;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import pool.party.feral.Feral;
import pool.party.feral.utility.IMinecraftInstance;
import pool.party.feral.utility.Utils;

public abstract class Command implements IMinecraftInstance {
    private final String name;
    private final String[] aliases;

    protected Command(String name, String... aliases) {
        this.name = name;
        this.aliases = aliases != null && aliases.length != 0 ? aliases : new String[] {name};
    }

    public final String getName() {
        return this.name;
    }

    public final String[] getAliases() {
        return (String[]) this.aliases.clone();
    }

    public final boolean matches(String label) {
        if (label == null) {
            return false;
        }

        if (this.name.equalsIgnoreCase(label)) {
            return true;
        }

        for (String alias : this.aliases) {
            if (alias.equalsIgnoreCase(label)) {
                return true;
            }
        }

        return false;
    }

    public void execute(CommandInput input) {}

    public List<String> suggest(CommandInput input) {
        return Collections.emptyList();
    }

    public int getSuggestionArgumentStart(CommandInput input) {
        return Math.max(0, input.argumentCount() - 1);
    }

    protected final void replyWithHeader(String message) {
        this.replyRaw(message);
    }

    protected final void reply(String message) {
        this.replyRaw(message);
    }

    protected final void replyTagged(CommandInput input, String message) {
        this.replyRaw("&7[&f" + input.getLabel().toLowerCase(Locale.ROOT) + "&7] &r" + message);
    }

    protected final void syntaxError() {
        this.replyRaw("&7Unknown command.");
    }

    protected final String prefixed(String commandName) {
        return this.getPrefix() + commandName;
    }

    protected final List<String> filterSuggestions(CommandInput input, List<String> options) {
        String query = input.argumentCount() == 0 ? "" : input.getArgument(input.argumentCount() - 1);
        List<String> matches = new ArrayList<>();

        for (String option : options) {
            if (query == null || query.isEmpty() || option.toLowerCase().startsWith(query.toLowerCase())) {
                matches.add(option);
            }
        }

        return matches;
    }

    protected final List<String> filterSuggestions(CommandInput input, String... options) {
        List<String> values = new ArrayList<>();
        Collections.addAll(values, options);
        return this.filterSuggestions(input, values);
    }

    private void replyRaw(String message) {
        Utils.sendMessage(this.formatOutput(message));
    }

    private String formatOutput(String message) {
        return Feral.commandManager != null ? Feral.commandManager.formatOutput(message) : message;
    }

    private String getPrefix() {
        return Feral.commandManager != null ? Feral.commandManager.getPrefix() : ".";
    }

    public void execute(String[] args) {}
}
