package pool.party.feral.module.impl.player;

import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.math.Direction;
import net.minecraft.world.HitResult;
import net.minecraft.world.HitResult.Type;
import pool.party.feral.Feral;
import pool.party.feral.event.ClientRotationEvent;
import pool.party.feral.event.PreUpdateEvent;
import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.RotationUtils;
import pool.party.feral.utility.Utils;

public class WaterBucket extends Module {
    public ButtonSetting pickupWater;
    public ButtonSetting silentAim;
    public ButtonSetting switchToItem;
    private int pickupSlot = -1;
    private int lastSlot = -1;

    public WaterBucket() {
        super("Water Bucket", Module.category.player);
        this.liteModule = true;
        this.registerSetting(this.pickupWater = new ButtonSetting("Pickup water", true));
        this.registerSetting(this.silentAim = new ButtonSetting("Silent aim", true));
        this.registerSetting(this.switchToItem = new ButtonSetting("Switch to item", true));
    }

    @Override
    public void onDisable() {
        this.pickupSlot = -1;
        this.lastSlot = -1;
    }

    @ForgeEvents.SubscribeEvent
    public void onPreUpdate(PreUpdateEvent e) {
        if (!Utils.nullCheck() || mc.isPaused()) {
            return;
        }

        boolean pickingUp = this.shouldPickup();
        if (!pickingUp) {
            this.pickupSlot = -1;
            this.lastSlot = -1;
            if (!this.fallCheck()) {
                return;
            }
        }

        IAccessorMinecraft input = (IAccessorMinecraft) mc;
        if (input.getRightClickDelayTimer() != 0
                || mc.player.hasItemInUse()
                || mc.interactionManager.isMiningBlock()
                || mc.player.abilities.flying
                || mc.player.abilities.creativeMode) {
            return;
        }

        // Use the last sent angles: this tick's movement packet comes after the click.
        boolean silent = this.silentAim.isToggled();
        float yaw = silent ? RotationUtils.serverRotations[0] : mc.player.yaw;
        float pitch = silent ? RotationUtils.serverRotations[1] : mc.player.pitch;
        if ((silent && pitch < 89.0F) || (!pickingUp && pitch < 80.0F)) {
            return;
        }
        HitResult target = silent
                ? RotationUtils.rayTraceCustom(mc.interactionManager.getReach(), yaw, pitch)
                : mc.crosshairTarget;
        if (target == null || (!pickingUp && (target.type != Type.BLOCK || target.face != Direction.UP))) {
            return;
        }

        if (pickingUp) {
            this.rightClick(input, target, yaw, pitch);
            Utils.switchSlot(this.lastSlot, false);
            this.pickupSlot = -1;
            this.lastSlot = -1;
            return;
        }

        int slot = this.getWaterBucketSlot();
        if (slot == -1) {
            return;
        }
        int selected = mc.player.inventory.selectedSlot;
        Utils.switchSlot(slot, false);
        this.rightClick(input, target, yaw, pitch);
        if (!this.holding(Items.BUCKET)) {
            Utils.switchSlot(selected, false);
            return;
        }
        if (this.pickupWater.isToggled()) {
            this.pickupSlot = slot;
            this.lastSlot = selected;
        }

        if (Feral.DEBUG) {
            Utils.sendModuleMessage(
                    this,
                    "&7Placed with motionY &d"
                            + Utils.round(mc.player.velocityY, 2)
                            + " &7and fall distance &d"
                            + Utils.round(mc.player.fallDistance, 2));
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onClientRotation(ClientRotationEvent e) {
        if (!this.silentAim.isToggled()
                || (ModuleManager.bedAura != null && ModuleManager.bedAura.shouldOverrideMouseOver())) {
            return;
        }

        if (this.shouldPickup() || (this.fallCheck() && this.getWaterBucketSlot() != -1)) {
            e.setYaw(mc.player.yaw);
            e.setPitch(90.0F);
        }
    }

    private boolean shouldPickup() {
        return this.pickupSlot == mc.player.inventory.selectedSlot && this.holding(Items.BUCKET);
    }

    private int getWaterBucketSlot() {
        if (this.holding(Items.WATER_BUCKET)) {
            return mc.player.inventory.selectedSlot;
        }
        return this.switchToItem.isToggled()
                ? Utils.findHotbarSlot(stack -> stack != null && stack.getItem() == Items.WATER_BUCKET)
                : -1;
    }

    private void rightClick(IAccessorMinecraft input, HitResult target, float yaw, float pitch) {
        LocalClientPlayerEntity player = mc.player;
        float oldYaw = player.yaw;
        float oldPitch = player.pitch;
        HitResult oldTarget = mc.crosshairTarget;
        try {
            // doUse reads the crosshair, but the bucket also ray-traces from the player's angles.
            player.yaw = yaw;
            player.pitch = pitch;
            mc.crosshairTarget = target;
            input.callRightClickMouse();
        } finally {
            mc.crosshairTarget = oldTarget;
            player.yaw = oldYaw;
            player.pitch = oldPitch;
        }
    }

    private boolean holding(Item item) {
        ItemStack held = mc.player.getDisplayItemInHand();
        return held != null && held.getItem() == item;
    }

    private boolean fallCheck() {
        return !mc.player.onGround && mc.player.fallDistance >= 3.3;
    }
}
