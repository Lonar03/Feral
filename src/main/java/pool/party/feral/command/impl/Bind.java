package pool.party.feral.command.impl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.lwjgl.input.Keyboard;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.module.Module;

public class Bind extends Command {
    public Bind() {
        super("bind", "b");
    }

    @Override
    public void execute(CommandInput input) {
        if (input.argumentCount() < 2) {
            this.syntaxError();
        } else {
            String action = input.getArgument(0);
            String moduleQuery;
            String keyToken;
            if (!"add".equalsIgnoreCase(action) && !"remove".equalsIgnoreCase(action)) {
                keyToken = input.getArgument(input.argumentCount() - 1);
                moduleQuery = this.joinArguments(input.getArguments(), 0, input.argumentCount() - 1);
            } else {
                if ("remove".equalsIgnoreCase(action)) {
                    String removeQuery = input.joinArguments(1);
                    Module module = CommandValues.findModule(removeQuery);
                    if (module == null && input.argumentCount() > 2) {
                        removeQuery = this.joinArguments(input.getArguments(), 1, input.argumentCount() - 1);
                        module = CommandValues.findModule(removeQuery);
                    }

                    if (module == null) {
                        this.replyWithHeader("&cModule not found.");
                        return;
                    }

                    module.setBind(0);
                    this.replyWithHeader("&7Unbound &b" + module.getName() + "&7.");
                    return;
                }

                if (input.argumentCount() < 3) {
                    this.syntaxError();
                    return;
                }

                keyToken = input.getArgument(input.argumentCount() - 1);
                moduleQuery = this.joinArguments(input.getArguments(), 1, input.argumentCount() - 1);
            }

            Module module = CommandValues.findModule(moduleQuery);
            if (module == null) {
                this.replyWithHeader("&cModule not found.");
            } else {
                int keycode = this.parseKey(keyToken);
                if (keycode == 0) {
                    this.replyWithHeader("&7Invalid key.");
                } else {
                    module.setBind(keycode);
                    this.replyWithHeader("&7Bound &b" + module.getName() + " &7to &b" + this.keyName(keycode) + "&7.");
                }
            }
        }
    }

    @Override
    public List<String> suggest(CommandInput input) {
        if (input.argumentCount() <= 1) {
            List<String> suggestions = new ArrayList<>(Arrays.asList("add", "remove"));
            suggestions.addAll(
                    CommandValues.matchingModuleNames(input.argumentCount() == 0 ? "" : input.joinArguments(0)));
            return this.filterSuggestions(input, suggestions);
        }

        String first = input.getArgument(0);
        if ("add".equalsIgnoreCase(first)) {
            if (input.argumentCount() == 2) {
                return CommandValues.matchingModuleNames(input.getArgument(1));
            }

            if (input.argumentCount() >= 3) {
                return this.filterSuggestions(input, "R", "F", "G", "V", "NONE");
            }
        } else {
            if ("remove".equalsIgnoreCase(first)) {
                return CommandValues.matchingModuleNames(input.joinArguments(1));
            }

            if (input.argumentCount() >= 2) {
                return this.filterSuggestions(input, "R", "F", "G", "V", "NONE");
            }
        }

        return new ArrayList<>();
    }

    @Override
    public int getSuggestionArgumentStart(CommandInput input) {
        return Math.max(0, input.argumentCount() - 1);
    }

    private int parseKey(String keyName) {
        if (keyName == null) {
            return 0;
        } else {
            return !"NONE".equalsIgnoreCase(keyName) && !"UNBOUND".equalsIgnoreCase(keyName)
                    ? Keyboard.getKeyIndex(keyName.toUpperCase())
                    : 0;
        }
    }

    private String keyName(int keycode) {
        return keycode == 0 ? "NONE" : Keyboard.getKeyName(keycode);
    }

    private String joinArguments(String[] values, int startInclusive, int endExclusive) {
        if (values != null && startInclusive < endExclusive) {
            StringBuilder builder = new StringBuilder();

            for (int i = startInclusive; i < endExclusive; i++) {
                if (i > startInclusive) {
                    builder.append(' ');
                }

                builder.append(values[i]);
            }

            return builder.toString();
        } else {
            return "";
        }
    }
}
