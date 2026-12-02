package pool.party.feral.command.impl;

import java.util.List;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.module.Module;

public class Unbind extends Command {
    public Unbind() {
        super("unbind", "ub");
    }

    @Override
    public void execute(CommandInput input) {
        if (input.argumentCount() == 0) {
            this.syntaxError();
        } else {
            Module module = CommandValues.findModule(input.joinArguments(0));
            if (module == null) {
                this.replyWithHeader("&cModule not found.");
            } else {
                module.setBind(0);
                this.replyWithHeader("&7Unbound &b" + module.getName() + "&7.");
            }
        }
    }

    @Override
    public List<String> suggest(CommandInput input) {
        return CommandValues.matchingModuleNames(input.argumentCount() == 0 ? "" : input.joinArguments(0));
    }

    @Override
    public int getSuggestionArgumentStart(CommandInput input) {
        return 0;
    }
}
