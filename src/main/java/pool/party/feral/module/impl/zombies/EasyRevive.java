package pool.party.feral.module.impl.zombies;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.entity.living.player.RemoteClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.mob.MobEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.SwordItem;
import net.minecraft.util.math.Box;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.PrePlayerInteractEvent;
import pool.party.feral.helper.zombies.ZombiesGameHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityPlayer;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.Utils;

/**
 * Downed players in Zombies are sleeping fake players (AntiBot calls them bots) with a revive hologram above them.
 * Easy Revive gives them a standing hitbox so they're easy to click. One hit starts the revive, which finishes 1.5 s
 * later unless the reviver dies or sneaks.
 *
 * <p>Revive Aura taps downed players in reach by itself: tick 1 sends the rotation, tick 2 swaps to the knife and
 * hits, tick 3 swaps back. Dying cancels the revive and blocks others from reviving meanwhile, so it only starts with
 * enough health, few zombies close by, and no teammate closer to the downed player.
 */
public class EasyRevive extends Module {
    private static final double REACH = 3.0;
    private static final double ZOMBIE_RADIUS_SQ = 4.0 * 4.0;
    /** Revive takes 1.5 s; tap the same player again only after it should have finished (or failed). */
    private static final long RETAP_MS = 2500L;
    /** "0" to "10", then "Any": the index is the count, the last option turns the check off (Alien Arcadium etc.). */
    private static final String[] MAX_ZOMBIES_OPTIONS = {"0", "1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "Any"};

    private static final int ANY_ZOMBIES = MAX_ZOMBIES_OPTIONS.length - 1;

    private final ButtonSetting reviveAura;
    private final SliderSetting minHealth;
    private final SliderSetting maxZombies;
    private final ButtonSetting skipIfTeammateCloser;
    private final ButtonSetting swapToKnife;
    private final KeySetting holdKey;

    private final Map<Integer, Long> lastTap = new HashMap<>();
    private PlayerEntity tapTarget;
    /** 0 idle, 1 rotation sent (hit next tick), 2 hit sent (swap back next tick). */
    private int phase;

    private int previousSlot = -1;

    public EasyRevive() {
        super("Easy Revive", Module.category.zombies);
        this.registerSetting(this.reviveAura = new ButtonSetting("Revive aura", false));
        this.registerSetting(this.minHealth = new SliderSetting("Min health", " HP", 8.0, 1.0, 20.0, 1.0));
        this.registerSetting(this.maxZombies = new SliderSetting("Max zombies nearby", 2, MAX_ZOMBIES_OPTIONS));
        this.registerSetting(this.skipIfTeammateCloser = new ButtonSetting("Skip if teammate closer", true));
        this.registerSetting(this.swapToKnife = new ButtonSetting("Swap to knife", true));
        this.registerSetting(this.holdKey = new KeySetting("Only while holding", 0));
        this.guiUpdate();
    }

    @Override
    public void guiUpdate() {
        boolean aura = this.reviveAura.isToggled();
        this.minHealth.setVisible(aura, this);
        this.maxZombies.setVisible(aura, this);
        this.skipIfTeammateCloser.setVisible(aura, this);
        this.swapToKnife.setVisible(aura, this);
        this.holdKey.setVisible(aura, this);
    }

    @Override
    public void guiButtonToggled(ButtonSetting setting) {
        if (setting == this.reviveAura) {
            this.guiUpdate();
        }
    }

    @Override
    public void onDisable() {
        this.swapBack();
        this.reset();
    }

    /** True while Revive Aura owns the rotation and the next hit (KillAura holds off). */
    public boolean isTapping() {
        return this.isEnabled() && this.phase != 0;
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

    /** Runs last so it overrides KillAura's rotation for the tick it needs. */
    @SubscribeEvent(priority = EventPriority.LAST)
    public void onClientRotation(ClientRotationEvent e) {
        if (!Utils.nullCheck() || !this.reviveAura.isToggled() || this.phase == 2) {
            return;
        }

        if (this.phase == 0) {
            this.tapTarget = this.findTarget();
            if (this.tapTarget == null) {
                return;
            }
            this.phase = 1;
        }

        float[] rotations =
                RotationUtils.getRotationsToPoint(this.tapTarget.x, this.tapTarget.y + 0.9, this.tapTarget.z);
        e.setYaw(rotations[0]);
        e.setPitch(rotations[1]);
    }

    /** Before KillAura (LOWEST) so the hit goes out first; KillAura skips the tick while {@link #isTapping()}. */
    @SubscribeEvent(priority = EventPriority.LOW)
    public void onPrePlayerInteract(PrePlayerInteractEvent e) {
        if (!Utils.nullCheck()) {
            this.reset();
            return;
        }

        if (this.phase == 2) {
            this.swapBack();
            this.reset();
        } else if (this.phase == 1) {
            if (this.tapTarget == null || !this.isValidTarget(this.tapTarget) || mc.screen != null) {
                this.reset();
                return;
            }

            if (this.swapToKnife.isToggled()) {
                int knife = Utils.findHotbarSlot(EasyRevive::isKnife);
                if (knife != -1 && knife != mc.player.inventory.selectedSlot) {
                    this.previousSlot = mc.player.inventory.selectedSlot;
                    Utils.switchSlot(knife, true);
                }
            }

            mc.player.swingArm();
            mc.interactionManager.attackEntity(mc.player, this.tapTarget);
            this.lastTap.put(this.tapTarget.getNetworkId(), System.currentTimeMillis());
            this.phase = 2;
        }
    }

    private PlayerEntity findTarget() {
        if (!ZombiesGameHelper.isInZombies()
                || mc.screen != null
                || mc.player.isSneaking()
                || mc.player.getHealth() < this.minHealth.getInput()
                || this.holdKey.getKey() != 0 && !this.holdKey.isPressed()
                || !this.maxZombies.is(ANY_ZOMBIES) && this.zombiesNearby() > this.maxZombies.getInput()) {
            return null;
        }

        long now = System.currentTimeMillis();
        this.lastTap.values().removeIf(time -> now - time > RETAP_MS);
        PlayerEntity best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Entity entity : mc.world.entities) {
            if (!(entity instanceof RemoteClientPlayerEntity) || this.lastTap.containsKey(entity.getNetworkId())) {
                continue;
            }

            PlayerEntity downed = (PlayerEntity) entity;
            if (!this.isValidTarget(downed)) {
                continue;
            }

            double distance = RotationUtils.distanceFromEyeToClosestOnAABB(downed);
            if (distance < bestDistance
                    && (!this.skipIfTeammateCloser.isToggled() || !this.teammateCloser(downed, distance))) {
                best = downed;
                bestDistance = distance;
            }
        }

        return best;
    }

    private boolean isValidTarget(PlayerEntity player) {
        return !player.removed
                && ((IAccessorEntityPlayer) player).isSleepingRaw()
                && hasReviveHologram(player)
                && RotationUtils.distanceFromEyeToClosestOnAABB(player) <= REACH;
    }

    /** The hologram is a named armor stand just above the body. Its exact text isn't checked yet. */
    private static boolean hasReviveHologram(PlayerEntity downed) {
        for (Entity entity : mc.world.entities) {
            if (entity instanceof ArmorStandEntity && entity.hasCustomName()) {
                double dx = entity.x - downed.x;
                double dz = entity.z - downed.z;
                double dy = entity.y - downed.y;
                if (dx * dx + dz * dz <= 1.5 * 1.5 && dy >= -0.5 && dy <= 3.0) {
                    return true;
                }
            }
        }

        return false;
    }

    /** A standing player (not us, not a downed body) closer to the downed player than us, within reach of them. */
    private static boolean teammateCloser(PlayerEntity downed, double ourDistance) {
        for (PlayerEntity player : mc.world.players) {
            if (player == mc.player || player == downed || ((IAccessorEntityPlayer) player).isSleepingRaw()) {
                continue;
            }

            double distance = Math.sqrt(player.squaredDistanceTo(downed.x, downed.y, downed.z));
            if (distance <= REACH && distance < ourDistance && Utils.isInTabList(player)) {
                return true;
            }
        }

        return false;
    }

    private int zombiesNearby() {
        int count = 0;
        for (Entity entity : mc.world.entities) {
            if (entity instanceof MobEntity
                    && ((MobEntity) entity).deathTicks == 0
                    && !entity.isInvisible()
                    && mc.player.squaredDistanceTo(entity.x, entity.y, entity.z) <= ZOMBIE_RADIUS_SQ) {
                count++;
            }
        }

        return count;
    }

    private static boolean isKnife(ItemStack stack) {
        return stack != null && stack.getItem() instanceof SwordItem;
    }

    private void swapBack() {
        if (this.previousSlot != -1 && Utils.nullCheck()) {
            Utils.switchSlot(this.previousSlot, true);
        }
        this.previousSlot = -1;
    }

    private void reset() {
        this.tapTarget = null;
        this.phase = 0;
    }
}
