package pool.party.feral.command.impl;

import java.util.ArrayList;
import java.util.List;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;

public class Toggle extends Command {
    public Toggle() {
        super("toggle", "toggle", "t");
    }

    @Override
    public void execute(CommandInput input) {
        if (input.argumentCount() == 0) {
            this.syntaxError();
        } else {
            Module module = CommandValues.findModule(input.joinArguments(0));
            if (module == null) {
                this.replyWithHeader("&cModule not found.");
            } else if (!module.canBeEnabled()) {
                this.replyWithHeader("&c" + module.getName() + " cannot be toggled.");
            } else {
                module.toggle();
                this.replyWithHeader(
                        "&7" + module.getName() + " " + (module.isEnabled() ? "&aenabled" : "&cdisabled") + "&7.");
            }
        }
    }

    @Override
    public List<String> suggest(CommandInput input) {
        List<String> completions = new ArrayList<>();
        String query = input.argumentCount() == 0 ? "" : input.joinArguments(0).toLowerCase();

        for (Module module : ModuleManager.modules) {
            if (module.canBeEnabled() && module.getName().toLowerCase().startsWith(query)) {
                completions.add(module.getName());
            }
        }

        return completions;
    }

    @Override
    public int getSuggestionArgumentStart(CommandInput input) {
        return 0;
    }
}
