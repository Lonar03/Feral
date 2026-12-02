package pool.party.feral.command.impl;

import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.other.FakeChat;
import pool.party.feral.utility.Utils;

public class FakeChatCommand extends Command {
    public FakeChatCommand() {
        super("fakechat");
    }

    @Override
    public void execute(CommandInput input) {
        if (Utils.nullCheck()) {
            if (input.argumentCount() > 0) {
                String raw = input.getRawMessage();
                int labelStart = raw.indexOf(input.getLabel(), 1);
                FakeChat.msg = raw.substring(labelStart + input.getLabel().length() + 1);
            }

            ModuleManager.getModule(FakeChat.class).enable();
        }
    }
}
