package pool.party.feral.module.impl.render;

import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

public class Holdlook extends Module {
    private final KeySetting rearCamKey;
    private final KeySetting frontCamKey;
    private boolean rearActive;
    private boolean frontActive;
    private int savedPerspective;

    public Holdlook() {
        super("Hold Look", Module.category.render);
        this.registerSetting(this.rearCamKey = new KeySetting("Rear cam", 0));
        this.registerSetting(this.frontCamKey = new KeySetting("Front cam", 0));
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent e) {
        if (e.phase == ForgeEvents.TickEvent.Phase.START && Utils.nullCheck()) {
            if (mc.screen != null) {
                if (this.rearActive || this.frontActive) {
                    Utils.setPerspective(0);
                    this.rearActive = false;
                    this.frontActive = false;
                }
            } else {
                boolean rearDown = this.rearCamKey.isPressed();
                boolean frontDown = this.frontCamKey.isPressed();
                if (rearDown && !this.rearActive) {
                    this.savedPerspective = mc.options.perspective;
                    Utils.setPerspective(1);
                    this.rearActive = true;
                } else if (!rearDown && this.rearActive) {
                    Utils.setPerspective(this.frontActive ? 2 : 0);
                    this.rearActive = false;
                }

                if (frontDown && !this.frontActive) {
                    if (!this.rearActive) {
                        this.savedPerspective = mc.options.perspective;
                    }

                    Utils.setPerspective(2);
                    this.frontActive = true;
                } else if (!frontDown && this.frontActive) {
                    Utils.setPerspective(this.rearActive ? 1 : 0);
                    this.frontActive = false;
                }
            }
        }
    }

    @Override
    public void onDisable() {
        if (this.rearActive || this.frontActive) {
            Utils.setPerspective(0);
            this.rearActive = false;
            this.frontActive = false;
        }
    }
}
