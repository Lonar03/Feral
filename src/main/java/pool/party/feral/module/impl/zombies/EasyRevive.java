package pool.party.feral.module.impl.zombies;

import net.minecraft.client.entity.living.player.RemoteClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.util.math.Box;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityPlayer;
import pool.party.feral.module.Module;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.utility.Utils;

public class EasyRevive extends Module {
    public EasyRevive() {
        super("Easy Revive", Module.category.zombies);
    }

    @SubscribeEvent
    public void re(RenderWorldLastEvent e) {
        if (Utils.nullCheck()) {
            for (Entity entity : mc.world.entities) {
                if (entity instanceof RemoteClientPlayerEntity) {
                    PlayerEntity player = (PlayerEntity) entity;
                    if (((IAccessorEntityPlayer) player).isSleepingRaw()) {
                        player.setShape(new Box(
                                player.x - 0.3,
                                player.y,
                                player.z - 0.3,
                                player.x + 0.3,
                                player.y + 1.8,
                                player.z + 0.3));
                    }
                }
            }
        }
    }
}
