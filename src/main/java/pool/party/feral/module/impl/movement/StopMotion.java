package pool.party.feral.module.impl.movement;

import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;

public class StopMotion extends Module {
    private ButtonSetting stopX;
    private ButtonSetting stopY;
    private ButtonSetting stopZ;

    public StopMotion() {
        super("Stop Motion", Module.category.movement, 0);
        this.registerSetting(this.stopX = new ButtonSetting("Stop X", true));
        this.registerSetting(this.stopY = new ButtonSetting("Stop Y", true));
        this.registerSetting(this.stopZ = new ButtonSetting("Stop Z", true));
    }

    @Override
    public void onEnable() {
        if (this.stopX.isToggled()) {
            mc.player.velocityX = 0.0;
        }

        if (this.stopY.isToggled()) {
            mc.player.velocityY = 0.0;
        }

        if (this.stopZ.isToggled()) {
            mc.player.velocityZ = 0.0;
        }

        this.disable();
    }
}
