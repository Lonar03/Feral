package pool.party.feral.module.impl.player;

import pool.party.feral.event.PrePlayerInputEvent;
import pool.party.feral.module.Module;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.SimulatedPlayer;
import pool.party.feral.utility.Utils;

public class AutoJump extends Module {
    public AutoJump() {
        super("Auto Jump", Module.category.player);
    }

    @ForgeEvents.SubscribeEvent
    public void onPrePlayerInput(PrePlayerInputEvent e) {
        if (Utils.nullCheck() && mc.screen == null && !mc.player.abilities.flying) {
            if (mc.player.onGround) {
                SimulatedPlayer sim = SimulatedPlayer.fromClientPlayer(mc.player.input);
                sim.tick();
                if (!sim.onGround && !e.isJump()) {
                    e.setJump(true);
                }
            }
        }
    }
}
