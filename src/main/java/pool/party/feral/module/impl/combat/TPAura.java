package pool.party.feral.module.impl.combat;

import net.minecraft.entity.living.player.PlayerEntity;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

public class TPAura extends Module {
    private SliderSetting range;
    private ButtonSetting weaponOnly;
    private double x = 0.0;
    private double z = 0.0;
    private double y = 0.0;

    public TPAura() {
        super("TPAura", Module.category.combat);
        this.registerSetting(this.range = new SliderSetting("Range", 0.0, 0.0, 50.0, 1.0));
        this.registerSetting(this.weaponOnly = new ButtonSetting("Weapon only", false));
    }

    @Override
    public void onEnable() {
        if (this.range.getInput() == 0.0) {
            Utils.sendMessage("&cTPAura range values are set to 0.");
            this.disable();
        } else {
            this.updatePosition();
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onLivingUpdate(ForgeEvents.LivingEvent.LivingUpdateEvent e) {
        if (Utils.nullCheck() && mc.player.damagedTime > 0 && mc.player.damagedTimer == mc.player.damagedTime) {
            this.updatePosition();
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onPreUpdate(PreUpdateEvent e) {
        if (!this.weaponOnly.isToggled() || Utils.holdingWeapon()) {
            double rangeSq = this.range.getInput() * this.range.getInput();

            for (PlayerEntity entityPlayer : mc.world.players) {
                if (entityPlayer != mc.player
                        && entityPlayer.deathTicks == 0
                        && !(mc.player.squaredDistanceTo(entityPlayer) > rangeSq)
                        && !AntiBot.isBot(entityPlayer)
                        && !Utils.isFriended(entityPlayer)) {
                    mc.player.setPosition(entityPlayer.x + this.x, entityPlayer.y + this.y, entityPlayer.z + this.z);
                    Utils.attackEntity(entityPlayer, true, false);
                    break;
                }
            }
        }
    }

    private void updatePosition() {
        this.x = Utils.randomizeInt(-15, 15) / 10.0;
        this.y = Utils.randomizeInt(10, 15) / 10.0;
        this.z = Utils.randomizeInt(-15, 15) / 10.0;
    }
}
