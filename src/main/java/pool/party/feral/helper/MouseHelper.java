package pool.party.feral.helper;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.LivingEntity;
import org.lwjgl.input.Mouse;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

public class MouseHelper {
    private static Minecraft mc = Minecraft.getInstance();
    private static List<Long> a = new ArrayList<>();
    private static List<Long> b = new ArrayList<>();
    public static long LL = 0L;
    public static long LR = 0L;
    private static int cachedWheelDelta = 0;
    private static boolean wheelDeltaCached = false;

    public static void updateWheelCache() {
        cachedWheelDelta = Mouse.getDWheel();
        wheelDeltaCached = true;
    }

    public static boolean isScrollDown(int key) {
        if (!wheelDeltaCached) {
            cachedWheelDelta = Mouse.getDWheel();
            wheelDeltaCached = true;
        }

        if (cachedWheelDelta != 0) {
            if (key == 1069) {
                return cachedWheelDelta > 0;
            }

            if (key == 1070) {
                return cachedWheelDelta < 0;
            }
        }

        return false;
    }

    public static void clearWheelCache() {
        wheelDeltaCached = false;
        cachedWheelDelta = 0;
    }

    @ForgeEvents.SubscribeEvent
    public void onMouse(ForgeEvents.MouseEvent e) {
        if (e.buttonstate) {
            if (e.button == 0) {
                aL();
                if (ModuleManager.debug != null
                        && ModuleManager.debug.shouldDebugAttacked()
                        && Utils.nullCheck()
                        && mc.screen == null
                        && mc.crosshairTarget != null) {
                    Entity en = mc.crosshairTarget.entity;
                    if (en != null) {
                        Utils.printInfo(en);
                    }
                }
            } else if (e.button == 1) {
                aR();
            } else if (e.button == 2
                    && ModuleManager.relationships != null
                    && ModuleManager.relationships.isEnabled()
                    && ModuleManager.relationships.middleClickFriends.isToggled()) {
                LivingEntity g = Utils.raytrace(200);
                if (g != null && !AntiBot.isBot(g)) {
                    String n = g.getName();
                    if (Utils.addFriend(n)) {
                        Utils.sendMessage("&7Added &afriend&7: &b" + n);
                    } else if (Utils.removeFriend(n)) {
                        Utils.sendMessage("&7Removed &afriend&7: &b" + n);
                    }
                }
            }
        }
    }

    public static void aL() {
        a.add(LL = System.currentTimeMillis());
    }

    public static void aR() {
        b.add(LR = System.currentTimeMillis());
    }

    public static int f() {
        a.removeIf(o -> o < System.currentTimeMillis() - 1000L);
        return a.size();
    }

    public static int i() {
        b.removeIf(o -> o < System.currentTimeMillis() - 1000L);
        return b.size();
    }
}
