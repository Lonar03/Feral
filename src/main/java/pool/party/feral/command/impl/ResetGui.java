package pool.party.feral.command.impl;

import pool.party.feral.Feral;
import pool.party.feral.clickgui.ClickGui;
import pool.party.feral.clickgui.components.impl.CategoryComponent;
import pool.party.feral.clickgui.components.impl.ModuleComponent;
import pool.party.feral.command.Command;
import pool.party.feral.command.CommandInput;

public class ResetGui extends Command {
    public ResetGui() {
        super("resetgui");
    }

    @Override
    public void execute(CommandInput input) {
        if (Feral.clickGui != null && ClickGui.categories != null) {
            for (CategoryComponent category : ClickGui.categories) {
                for (ModuleComponent module : category.getModules()) {
                    module.restoreOpenState(false);
                }
            }

            Feral.clickGui.resetPositions();
            if (Feral.currentProfile != null) {
                Feral.currentProfile.getModule().saved = false;
            }
        }

        this.replyTagged(input, "&7Reset GUI positions.");
    }
}
