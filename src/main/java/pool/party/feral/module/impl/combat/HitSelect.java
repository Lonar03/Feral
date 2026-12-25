package pool.party.feral.module.impl.combat;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.attribute.AttributeModifier;
import net.minecraft.entity.living.attribute.EntityAttributes;
import net.minecraft.entity.living.effect.StatusEffect;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.world.HitResult;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.PreAttackEvent;
import pool.party.feral.helper.PingHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.ItemListSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.Utils;

public final class HitSelect extends Module {
    private final SliderSetting hurtTime = new SliderSetting("Hurt time", 4, 0, 10, 1);
    private final ButtonSetting swing = new ButtonSetting("Swing", true);
    private final ButtonSetting weaponsOnly, ignoreTeammates, playersOnly, blacklist, autoHurtTime;
    private final ItemListSetting blacklistedItems;
    private final Map<LivingEntity, Window> windows = new HashMap<>();

    public HitSelect() {
        super("Hit Select", category.combat);
        registerSetting(hurtTime);
        registerSetting(swing);
        GroupSetting conditions = new GroupSetting("Conditions");
        registerSetting(conditions);
        registerSetting(weaponsOnly = new ButtonSetting(conditions, "Weapons only", false, "Weapons only"));
        registerSetting(ignoreTeammates = new ButtonSetting(conditions, "Ignore teammates", true, "Ignore teammates"));
        registerSetting(playersOnly = new ButtonSetting(conditions, "Players only", true));
        registerSetting(blacklist = new ButtonSetting(conditions, "Item blacklist", false, "Item blacklist"));
        registerSetting(blacklistedItems = new ItemListSetting(conditions, "Blacklisted items", "Blacklisted items"));
        registerSetting(autoHurtTime = new ButtonSetting(conditions, "Auto hurt time", false));
        closetModule = liteModule = true;
    }

    @Override
    public void guiUpdate() {
        blacklistedItems.setVisible(blacklist.isToggled(), this);
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LAST)
    public void onPreAttack(PreAttackEvent event) {
        HitResult hit = event.objectMouseOver;
        if (hit == null || hit.type != HitResult.Type.ENTITY || !(hit.entity instanceof LivingEntity)) return;
        // KillAura checks its target before scheduling either kind of click.
        if (ModuleManager.killAura != null && ModuleManager.killAura.dispatchingAttack()) return;
        if (shouldCancelHit((LivingEntity) hit.entity)) event.setCanceled(true);
    }

    boolean shouldCancelHit(LivingEntity target) {
        if (!isEnabled()
                || !Utils.nullCheck()
                || playersOnly.isToggled() && !(target instanceof PlayerEntity)
                || weaponsOnly.isToggled() && !Utils.holdingWeapon()
                || blacklist.isToggled() && blacklistedItems.matches(mc.player.getDisplayItemInHand())
                || ignoreTeammates.isToggled()
                        && target instanceof PlayerEntity
                        && Utils.isTeammate((PlayerEntity) target)) return false;
        Window window = windows.get(target);
        if (window == null) {
            // Sample once per window. Later server hurt updates don't restart the timer.
            if (target.damagedTimer > 0) windows.put(target, new Window(target.damagedTimer, damage(target)));
            return false;
        }
        if (window.remaining <= threshold()) return false;
        float damage = damage(target);
        if (window.damage > damage) {
            window.damage = damage;
            return false;
        }
        if (mc.player.damagedTimer > 0 || !mc.player.isSprinting()) return false;
        if (swing.isToggled()) Utils.setSwinging();
        return true;
    }

    private int threshold() {
        int manual = (int) hurtTime.getInput();
        if (!autoHurtTime.isToggled()) return manual;
        return Math.min(10, (int) Math.round(PingHelper.recentPingOr(manual * 50) / 50.0));
    }

    private static float damage(LivingEntity target) {
        ItemStack held = mc.player.getItemInHand();
        float base = 1;
        if (held != null) {
            for (AttributeModifier modifier :
                    held.getAttributeModifiers().get(EntityAttributes.ATTACK_DAMAGE.getName())) {
                base += (float) modifier.get();
            }
        }
        float bonus = EnchantmentHelper.modifyDamage(held, target.getMobType());
        if (base <= 0 && bonus <= 0) return 0;
        if (base > 0
                && mc.player.fallDistance > 0
                && !mc.player.onGround
                && !mc.player.isClimbing()
                && !mc.player.isInWater()
                && !mc.player.hasStatusEffect(StatusEffect.BLINDNESS)
                && mc.player.vehicle == null) {
            base *= 1.5F;
        }
        return base + bonus;
    }

    @ForgeEvents.SubscribeEvent
    public void onTick(GameTickEvent event) {
        if (!windows.isEmpty()) windows.values().removeIf(window -> --window.remaining <= 0);
        if (autoHurtTime.isToggled() && mc.player != null && mc.player.ticks >= 40 && PingHelper.canRefresh())
            PingHelper.refreshIfNeeded();
    }

    @ForgeEvents.SubscribeEvent
    public void onUnload(ForgeEvents.WorldEvent.Unload event) {
        windows.clear();
    }

    @Override
    public void onDisable() {
        windows.clear();
    }

    private static final class Window {
        int remaining;
        float damage;

        Window(int remaining, float damage) {
            this.remaining = remaining;
            this.damage = damage;
        }
    }
}
