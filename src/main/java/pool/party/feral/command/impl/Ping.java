package pool.party.feral.command.impl;

import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.helper.PingHelper;

public class Ping extends Command {
    public Ping() {
        super("ping");
    }

    @Override
    public void execute(CommandInput input) {
        PingHelper.checkPing();
    }
}
