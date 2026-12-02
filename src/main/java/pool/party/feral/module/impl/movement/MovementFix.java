package pool.party.feral.module.impl.movement;

import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.DescriptionSetting;

public class MovementFix extends Module {
    public MovementFix() {
        super("Movement Fix", Module.category.movement);
        this.registerSetting(new DescriptionSetting("Aligns input with rotations"));
    }
}
