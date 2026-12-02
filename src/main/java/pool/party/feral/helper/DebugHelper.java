package pool.party.feral.helper;

import pool.party.feral.Feral;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.IMinecraftInstance;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;

public class DebugHelper implements IMinecraftInstance {
    public static boolean MIXIN;
    public static boolean BACKGROUND;

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent ev) {
        if (Feral.DEBUG
                && ev.phase == ForgeEvents.TickEvent.Phase.END
                && Utils.nullCheck()
                && ModuleManager.debug.debugBPS.isToggled()
                && mc.screen == null) {
            RenderUtils.renderBPS(true, true);
        }
    }

    public static void debugMixin(Object obj, String message) {
        if (MIXIN) {
            Utils.sendMessage("&d" + obj.getClass().getSimpleName() + "&7: " + message);
        }
    }
}
