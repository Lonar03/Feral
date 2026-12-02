package pool.party.feral.module.impl.movement;

import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.utility.Utils;

public class VClip extends Module {
    private SliderSetting distance;
    private ButtonSetting sendMessage;

    public VClip() {
        super("VClip", Module.category.movement, 0);
        this.registerSetting(this.distance = new SliderSetting("Distance", 3.0, -20.0, 20.0, 0.5));
        this.registerSetting(this.sendMessage = new ButtonSetting("Send message", true));
    }

    @Override
    public void onEnable() {
        double distance = this.distance.getInput();
        if (this.distance.getInput() != 0.0) {
            mc.player.setPosition(mc.player.x, mc.player.y + distance, mc.player.z);
            if (this.sendMessage.isToggled()) {
                Utils.sendMessage("&7Teleported you " + (distance > 0.0 ? "upwards" : "downwards") + " by &b" + distance
                        + " &7blocks.");
            }
        }

        this.disable();
    }
}
