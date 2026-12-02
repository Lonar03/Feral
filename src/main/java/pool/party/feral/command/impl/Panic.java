package pool.party.feral.command.impl;

import java.util.LinkedHashSet;
import java.util.Set;
import pool.party.feral.Feral;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;

public class Panic extends Command {
    public Panic() {
        super("panic");
    }

    @Override
    public void execute(CommandInput input) {
        Set<Module> modules = new LinkedHashSet<>(ModuleManager.modules);
        if (Feral.scriptManager != null) {
            modules.addAll(Feral.scriptManager.scripts.values());
        }

        int count = 0;

        for (Module module : modules) {
            if (module.isEnabled()) {
                module.disable();
                count++;
            }
        }

        if (count == 0) {
            this.replyTagged(input, "&cNo modules enabled.");
        } else {
            if (Feral.currentProfile != null) {
                Feral.currentProfile.getModule().saved = false;
            }

            this.replyTagged(input, "&7Disabled &b" + count + " &7enabled modules.");
        }
    }
}
