package pool.party.feral.module.impl.render;

import java.util.ArrayList;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import pool.party.feral.Feral;
import pool.party.feral.module.Module;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;

public class Tracers extends Module {
    public ButtonSetting showInvis;
    public ColorSetting color;
    public ButtonSetting rainbow;
    public SliderSetting lineWidth;
    private boolean viewBobbingEnabled;
    private final ArrayList<Entity> trackedEntities = new ArrayList<>();

    public Tracers() {
        super("Tracers", Module.category.render);
        this.registerSetting(this.showInvis = new ButtonSetting("Show invis", true));
        this.registerSetting(this.lineWidth = new SliderSetting("Line Width", 1.0, 1.0, 5.0, 1.0));
        this.registerSetting(this.color = new ColorSetting("Color", 0, 255, 0));
        this.registerSetting(this.rainbow = new ButtonSetting("Rainbow", false));
    }

    @Override
    public void onEnable() {
        this.viewBobbingEnabled = mc.options.viewBobbing;
        if (this.viewBobbingEnabled) {
            mc.options.viewBobbing = false;
        }
    }

    @Override
    public void onDisable() {
        mc.options.viewBobbing = this.viewBobbingEnabled;
        this.trackedEntities.clear();
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        this.trackedEntities.clear();
    }

    @Override
    public void onUpdate() {
        if (mc.options.viewBobbing) {
            mc.options.viewBobbing = false;
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            this.updateTrackedEntities();
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorldLast(ForgeEvents.RenderWorldLastEvent e) {
        if (Utils.nullCheck() && !this.trackedEntities.isEmpty()) {
            int rgb = this.rainbow.isToggled() ? Utils.getChroma(2L, 0L) : this.color.getColor();

            float width = (float) this.lineWidth.getInput();
            for (int i = 0; i < this.trackedEntities.size(); i++) {
                RenderUtils.drawTracerLine(this.trackedEntities.get(i), rgb, width, e.partialTicks);
            }
        }
    }

    private void updateTrackedEntities() {
        this.trackedEntities.clear();
        if (Utils.nullCheck() && mc.world != null) {
            if (Feral.DEBUG) {
                for (Entity entity : mc.world.entities) {
                    if (entity instanceof LivingEntity && entity != mc.player) {
                        this.trackedEntities.add(entity);
                    }
                }
            } else {
                for (PlayerEntity player : mc.world.players) {
                    if (player != mc.player
                            && player.deathTicks == 0
                            && (this.showInvis.isToggled() || !player.isInvisible())
                            && !AntiBot.isBot(player)) {
                        this.trackedEntities.add(player);
                    }
                }
            }
        }
    }
}
