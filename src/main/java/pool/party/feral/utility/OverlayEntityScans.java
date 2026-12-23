package pool.party.feral.utility;

import java.util.Collections;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.minigames.BedWars;
import pool.party.feral.module.impl.render.DamageTags;
import pool.party.feral.module.impl.render.HoloVis;
import pool.party.feral.module.impl.render.ItemESP;
import pool.party.feral.module.impl.render.MobESP;
import pool.party.feral.module.impl.render.TNTTimer;
import pool.party.feral.module.impl.render.Trajectories;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.ClientTickEvent;
import pool.party.feral.utility.WorldEntityScan.Kind;

/** Plans shared discovery only. Each subscriber still reads entity properties in its own callback. */
public final class OverlayEntityScans {
    private OverlayEntityScans() {}

    public static List<Entity> render(RenderWorldLastEvent event, Minecraft mc, Kind requested) {
        World world = mc.world;
        if (world == null) return Collections.emptyList();
        if (mc.player == null) return world.entities;
        // Use current settings only to decide whether sharing is worth it. The caller always requests
        // its own kind, even if it was disabled after the bus took its listener snapshot.
        int kinds = requested.bit();
        Module items = ModuleManager.getModule(ItemESP.class);
        if (items instanceof ItemESP && items.isEnabled() && ((ItemESP) items).hasVisibleOverlay()) {
            kinds |= Kind.ITEMS.bit();
        }
        if (enabled(HoloVis.class)) {
            kinds |= Kind.ARMOR_STANDS.bit();
        }
        int livingConsumers = (enabled(MobESP.class) ? 1 : 0) + (enabled(DamageTags.class) ? 1 : 0);
        Module bedWars = ModuleManager.getModule(BedWars.class);
        if (bedWars instanceof BedWars && bedWars.isEnabled() && ((BedWars) bedWars).dragonFeaturesEnabled()) {
            livingConsumers++;
        }
        if (livingConsumers != 0) {
            kinds |= Kind.LIVING.bit();
        }
        Module trajectories = ModuleManager.getModule(Trajectories.class);
        if (trajectories instanceof Trajectories && trajectories.isEnabled()) {
            Trajectories paths = (Trajectories) trajectories;
            if (paths.showsThrownProjectiles()) kinds |= Kind.THROWN_PROJECTILES.bit();
            if (paths.showsPrimedTnt()) kinds |= Kind.PRIMED_TNT.bit();
        }
        return Integer.bitCount(kinds) > 1 || livingConsumers > 1
                ? event.entityCandidates(world, kinds, requested)
                : event.existingEntityCandidates(world, requested);
    }

    public static List<Entity> tick(ClientTickEvent event, Minecraft mc, Kind requested) {
        // The global Zombies helper uses both buckets on tick END, even outside a Zombies match.
        int kinds = requested.bit() | Kind.LIVING.bit() | Kind.ARMOR_STANDS.bit();
        if (mc.player != null && enabled(TNTTimer.class)) kinds |= Kind.PRIMED_TNT.bit();
        Module paths = ModuleManager.getModule(Trajectories.class);
        if (paths instanceof Trajectories && paths.isEnabled() && ((Trajectories) paths).checksPearls()) {
            kinds |= Kind.THROWN_PROJECTILES.bit();
        }
        return event.entityCandidates(mc.world, kinds, requested);
    }

    private static boolean enabled(Class<? extends Module> type) {
        Module module = ModuleManager.getModule(type);
        return module != null && module.isEnabled();
    }
}
