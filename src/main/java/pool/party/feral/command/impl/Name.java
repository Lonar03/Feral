package pool.party.feral.command.impl;

import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.system.SystemUtils;

public class Name extends Command {
    public Name() {
        super("name", "ign", "name");
    }

    @Override
    public void execute(CommandInput input) {
        if (Utils.nullCheck()) {
            SystemUtils.addToClipboard(mc.player.getName());
            this.replyWithHeader("&7Copied &b" + mc.player.getName() + " &7to clipboard");
        }
    }
}
