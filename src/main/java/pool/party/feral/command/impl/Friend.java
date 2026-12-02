package pool.party.feral.command.impl;

import java.util.List;
import pool.party.feral.Feral;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.utility.PlayerRelationsManager;
import pool.party.feral.utility.Utils;

public class Friend extends Command {
    public Friend() {
        super("friend", "friend", "f");
    }

    @Override
    public void execute(CommandInput input) {
        if (input.argumentCount() != 0) {
            if (input.argumentCount() != 1) {
                this.syntaxError();
            } else {
                String name = input.getArgument(0);
                if ("clear".equalsIgnoreCase(name)) {
                    int cleared = Feral.playerRelationsManager.getCount(PlayerRelationsManager.RelationType.FRIEND);
                    Feral.playerRelationsManager.clearFriends();
                    this.replyWithHeader("&b" + cleared + " &7friend" + (cleared == 1 ? "" : "s") + " cleared.");
                } else {
                    if (Utils.addFriend(name)) {
                        this.replyWithHeader("&7Added &afriend&7: &b" + name);
                    } else {
                        Utils.removeFriend(name);
                        this.replyWithHeader("&7Removed &afriend&7: &b" + name);
                    }
                }
            }
        } else {
            List<PlayerRelationsManager.PlayerEntry> entries =
                    Feral.playerRelationsManager.getEntries(PlayerRelationsManager.RelationType.FRIEND);
            this.replyWithHeader("&b" + entries.size() + " &7friend" + (entries.size() == 1 ? "" : "s") + ".");

            for (PlayerRelationsManager.PlayerEntry entry : entries) {
                this.replyWithHeader(" &b" + entry.getDisplayName());
            }
        }
    }
}
