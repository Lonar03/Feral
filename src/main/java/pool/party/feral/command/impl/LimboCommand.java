package pool.party.feral.command.impl;

import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.network.Limbo;

public class LimboCommand extends Command {
    public LimboCommand() {
        super("limbo");
    }

    @Override
    public void execute(CommandInput input) {
        ModuleManager.getModule(Limbo.class).enable();
    }
}
