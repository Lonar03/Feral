package pool.party.feral.module.impl.render;

import net.minecraft.entity.living.LivingEntity;
import pool.party.feral.module.Module;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;

public class NoRender extends Module {
    public NoRender() {
        super("No Render", Module.category.render);
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRenderLiving(ForgeEvents.RenderLivingEvent.Pre<?> event) {
        if (event.entity instanceof LivingEntity) {
            LivingEntity entity = event.entity;
            if (entity != mc.player && !entity.isAlive()) {
                event.setCanceled(true);
            }
        }
    }
}
