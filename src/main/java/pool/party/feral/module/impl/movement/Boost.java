package pool.party.feral.module.impl.movement;

import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.utility.Utils;

public class Boost extends Module {
    private SliderSetting multiplier;
    private SliderSetting time;
    private int ticks = 0;
    private boolean timerDisabled = false;

    public Boost() {
        super("Boost", Module.category.movement);
        this.registerSetting(new DescriptionSetting("20 ticks are in 1 second"));
        this.registerSetting(this.multiplier = new SliderSetting("Multiplier", "x", 2.0, 1.0, 3.0, 0.05));
        this.registerSetting(this.time = new SliderSetting("Time", " tick", 15.0, 1.0, 80.0, 1.0));
    }

    @Override
    public void onEnable() {
        if (ModuleManager.timer.isEnabled()) {
            this.timerDisabled = true;
            ModuleManager.timer.disable();
        }
    }

    @Override
    public void onDisable() {
        this.ticks = 0;
        if (((IAccessorMinecraft) mc).getTimer().tpsScale != 1.0F) {
            Utils.resetTimer();
        }

        if (this.timerDisabled) {
            ModuleManager.timer.enable();
        }

        this.timerDisabled = false;
    }

    @Override
    public void onUpdate() {
        if (this.ticks == 0) {
            this.ticks = mc.player.ticks;
        }

        ((IAccessorMinecraft) mc).getTimer().tpsScale = (float) this.multiplier.getInput();
        if (this.ticks == mc.player.ticks - this.time.getInput()) {
            Utils.resetTimer();
            this.disable();
        }
    }
}
