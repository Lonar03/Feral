package pool.party.feral.command.impl;

import net.minecraft.text.LiteralText;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.utility.Utils;

public class Clear extends Command {
    public Clear() {
        super("clear");
    }

    @Override
    public void execute(CommandInput input) {
        if (Utils.nullCheck()) {
            for (int i = 0; i < 30; i++) {
                mc.player.sendMessage(new LiteralText(""));
            }
        }
    }
}
