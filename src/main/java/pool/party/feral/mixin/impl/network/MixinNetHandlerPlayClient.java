package pool.party.feral.mixin.impl.network;

import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.network.handler.ClientPlayNetworkHandler;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.BlocksUpdateS2CPacket.BlockUpdate;
import net.minecraft.network.packet.s2c.play.EntityEquipmentS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityEventS2CPacket;
import net.minecraft.network.packet.s2c.play.EntityVelocityS2CPacket;
import net.minecraft.network.packet.s2c.play.ExplosionS2CPacket;
import net.minecraft.network.packet.s2c.play.InventoryMenuConfirmS2CPacket;
import net.minecraft.network.packet.s2c.play.InventoryMenuContentS2CPacket;
import net.minecraft.network.packet.s2c.play.InventoryMenuSlotContentS2CPacket;
import net.minecraft.network.packet.s2c.play.PlayerMoveS2CPacket;
import net.minecraft.network.packet.s2c.play.TeamS2CPacket;
import net.minecraft.network.packet.s2c.play.WorldChunkS2CPacket;
import net.minecraft.network.packet.s2c.play.WorldChunksS2CPacket;
import net.minecraft.world.explosion.Explosion;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.At.Shift;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pool.party.feral.event.PlayerTeleportEvent;
import pool.party.feral.event.PreEntityVelocityEvent;
import pool.party.feral.event.PreExplosionPacketEvent;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.mixin.interfaces.IMixinExplosion;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.platform.ornithe.ForgeEvents.LivingEvent.LivingKnockbackEvent;
import pool.party.feral.utility.RenderInventory;
import pool.party.feral.utility.SharedBlockHighlightCache;

@Mixin(ClientPlayNetworkHandler.class)
public class MixinNetHandlerPlayClient {
    @Shadow
    private boolean started;

    @Shadow
    private ClientWorld world;

    @Inject(method = "handleTeam", at = @At("RETURN"))
    private void feral$teamApplied(TeamS2CPacket packet, CallbackInfo ci) {
        if (ModuleManager.bedwars != null) ModuleManager.bedwars.onTeamUpdate(packet);
    }

    @Inject(method = "handleWorldChunk", at = @At("RETURN"))
    private void feral$worldChunkApplied(WorldChunkS2CPacket packet, CallbackInfo ci) {
        SharedBlockHighlightCache cache = SharedBlockHighlightCache.get();
        boolean full = packet.isFull();
        int sections = packet.getSections();
        if (full && sections == 0) {
            cache.onChunkUnloaded(this.world, packet.getChunkX(), packet.getChunkZ());
        } else {
            cache.onChunkUpdated(this.world, packet.getChunkX(), packet.getChunkZ(), full ? 0xffff : sections, full);
        }
    }

    @Inject(method = "handleWorldChunks", at = @At("RETURN"))
    private void feral$worldChunksApplied(WorldChunksS2CPacket packet, CallbackInfo ci) {
        SharedBlockHighlightCache cache = SharedBlockHighlightCache.get();
        for (int i = 0; i < packet.getChunkCount(); i++) {
            // Bulk entries are full replacements even when their section mask is empty.
            cache.onChunkUpdated(this.world, packet.getChunkX(i), packet.getChunkZ(i), 0xffff, true);
        }
    }

    @Inject(
            method = "handleInventoryMenuSlotContent",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/PacketUtils;ensureOnSameThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/handler/PacketHandler;Lnet/minecraft/util/BlockableEventLoop;)V",
                            shift = Shift.AFTER))
    private void feral$trackSetSlot(InventoryMenuSlotContentS2CPacket packet, CallbackInfo ci) {
        if (ModuleManager.autoSwap != null) {
            ModuleManager.autoSwap.processSetSlot(packet);
        }
    }

    @Inject(method = "handleInventoryMenuSlotContent", at = @At("RETURN"))
    private void feral$cursorApplied(InventoryMenuSlotContentS2CPacket packet, CallbackInfo ci) {
        RenderInventory.invalidate();
        if (packet.getMenuId() == -1 && ModuleManager.inventory != null) {
            ModuleManager.inventory.onCursorApplied();
        }
    }

    @Inject(
            method = "handleInventoryMenuContent",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/PacketUtils;ensureOnSameThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/handler/PacketHandler;Lnet/minecraft/util/BlockableEventLoop;)V",
                            shift = Shift.AFTER))
    private void feral$trackWindowItems(InventoryMenuContentS2CPacket packet, CallbackInfo ci) {
        if (ModuleManager.autoSwap != null) {
            ModuleManager.autoSwap.processWindowItems(packet);
        }
    }

    @Inject(method = "handleInventoryMenuContent", at = @At("RETURN"))
    private void feral$inventoryContentsApplied(InventoryMenuContentS2CPacket packet, CallbackInfo ci) {
        RenderInventory.invalidate();
        if (ModuleManager.inventory != null) {
            ModuleManager.inventory.onMenuContents(packet.getMenuId());
        }
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new ReceivePacketEvent.InventoryApplied(packet));
    }

    @Inject(method = "handleEntityEquipment", at = @At("RETURN"))
    private void feral$equipmentApplied(EntityEquipmentS2CPacket packet, CallbackInfo ci) {
        LocalClientPlayerEntity player = Minecraft.getInstance().player;
        if (player != null && packet.getId() == player.getNetworkId()) RenderInventory.invalidate();
    }

    @Inject(method = "handleEntityEvent", at = @At("RETURN"))
    private void feral$itemConsumed(EntityEventS2CPacket packet, CallbackInfo ci) {
        // Finishing item use can replace the selected stack without a slot packet.
        if (packet.getEvent() == 9) RenderInventory.invalidate();
    }

    @Inject(method = "handleInventoryMenuConfirm", at = @At("RETURN"))
    private void feral$onMenuConfirm(InventoryMenuConfirmS2CPacket packet, CallbackInfo ci) {
        if (ModuleManager.inventory != null) {
            ModuleManager.inventory.onMenuConfirm(packet.getMenuId(), packet.getActionId(), packet.getAccepted());
        }
    }

    @Inject(
            method = "handleBlockUpdate",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/PacketUtils;ensureOnSameThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/handler/PacketHandler;Lnet/minecraft/util/BlockableEventLoop;)V",
                            shift = Shift.AFTER))
    private void feral$trackBlockChange(BlockUpdateS2CPacket packet, CallbackInfo ci) {
        if (ModuleManager.autoSwap != null) {
            ModuleManager.autoSwap.processBlockChange(packet.getPos(), packet.getBlockState());
        }
    }

    @Inject(
            method = "handleBlocksUpdate",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/PacketUtils;ensureOnSameThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/handler/PacketHandler;Lnet/minecraft/util/BlockableEventLoop;)V",
                            shift = Shift.AFTER))
    private void feral$trackMultiBlockChange(BlocksUpdateS2CPacket packet, CallbackInfo ci) {
        if (ModuleManager.autoSwap != null) {
            for (BlockUpdate update : packet.getUpdates()) {
                ModuleManager.autoSwap.processBlockChange(update.getBlockPos(), update.getBlockState());
            }
        }
    }

    @Inject(method = "handlePlayerMove", at = @At("HEAD"))
    public void handlePlayerPosLookPre(PlayerMoveS2CPacket packetIn, CallbackInfo ci) {
        PlayerTeleportEvent e = new PlayerTeleportEvent(packetIn);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(e);
        if (e.isCanceled()) {
            ci.cancel();
        }
    }

    @Inject(
            method = "handlePlayerMove",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/PacketUtils;ensureOnSameThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/handler/PacketHandler;Lnet/minecraft/util/BlockableEventLoop;)V",
                            shift = Shift.AFTER))
    private void feral$onApplyingCorrection(PlayerMoveS2CPacket packet, CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new PlayerTeleportEvent.Applying(packet, this.started));
    }

    @Inject(method = "handlePlayerMove", at = @At("RETURN"))
    public void handlePlayerPosLook(PlayerMoveS2CPacket packetIn, CallbackInfo ci) {
        ModuleManager.noRotate.handlePlayerPosLook(packetIn);
    }

    @Inject(method = "handleEntityVelocity", at = @At("HEAD"), cancellable = true)
    public void handleEntityVelocityInjection(EntityVelocityS2CPacket packet, CallbackInfo ci) {
        PreEntityVelocityEvent preEntityVelocityEvent = new PreEntityVelocityEvent(packet);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(preEntityVelocityEvent);
        if (preEntityVelocityEvent.isCanceled()) {
            ci.cancel();
        }
    }

    @Inject(
            method = "handleEntityVelocity",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/Entity;lerpVelocity(DDD)V", shift = Shift.AFTER))
    private void onEntityVelocityApplied(EntityVelocityS2CPacket packet, CallbackInfo ci) {
        LocalClientPlayerEntity player = Minecraft.getInstance().player;
        if (player != null && packet.getId() == player.getNetworkId()) {
            feral$notifyKnockback(
                    player,
                    packet.getVelocityX() / 8000.0,
                    packet.getVelocityY() / 8000.0,
                    packet.getVelocityZ() / 8000.0);
        }
        if (ModuleManager.velocity != null) {
            ModuleManager.velocity.onEntityVelocityApplied(packet);
        }
    }

    @Inject(method = "handleExplosion", at = @At("RETURN"))
    private void feral$onExplosionVelocity(ExplosionS2CPacket packet, CallbackInfo ci) {
        LocalClientPlayerEntity player = Minecraft.getInstance().player;
        feral$notifyKnockback(
                player, packet.getPlayerVelocityX(), packet.getPlayerVelocityY(), packet.getPlayerVelocityZ());
    }

    @Unique
    private static void feral$notifyKnockback(LocalClientPlayerEntity player, double x, double y, double z) {
        if (player != null && x * x + y * y + z * z >= .005 * .005) {
            ForgeEvents.MinecraftForge.EVENT_BUS.post(new LivingKnockbackEvent(player));
        }
    }

    @Inject(method = "handleExplosion", at = @At("HEAD"), cancellable = true)
    public void handleExplosionInjection(ExplosionS2CPacket packet, CallbackInfo ci) {
        PreExplosionPacketEvent event = new PreExplosionPacketEvent(packet);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(event);
        if (event.isCanceled()) {
            ci.cancel();
        }
    }

    @Redirect(
            method = "handleExplosion",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/explosion/Explosion;damageBlocks(Z)V"))
    private void feral$handleLaunchExplosion(Explosion explosion, boolean particles, ExplosionS2CPacket packet) {
        if (ModuleManager.longJump != null && ModuleManager.longJump.shouldHideLaunchExplosion(packet)) {
            ((IMixinExplosion) explosion).hideEffects();
        }

        explosion.damageBlocks(particles);
    }

    // The Zombies/KeepInventory hooks below run after the main-thread handoff, so they fire once per packet.

    @Inject(
            method = "handleOpenInventoryMenu",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/PacketUtils;ensureOnSameThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/handler/PacketHandler;Lnet/minecraft/util/BlockableEventLoop;)V",
                            shift = At.Shift.AFTER))
    private void feral$onOpenWindow(
            net.minecraft.network.packet.s2c.play.OpenInventoryMenuS2CPacket packet, CallbackInfo ci) {
        String title = packet.getDisplayName() != null ? packet.getDisplayName().getString() : null;
        pool.party.feral.module.impl.player.KeepInventory.onOpenWindowPacket(packet.getMenuId(), title);
    }

    @Inject(
            method = "handleCloseInventoryMenu",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/PacketUtils;ensureOnSameThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/handler/PacketHandler;Lnet/minecraft/util/BlockableEventLoop;)V",
                            shift = At.Shift.AFTER))
    private void feral$onCloseWindow(
            net.minecraft.network.packet.s2c.play.CloseInventoryMenuS2CPacket packet, CallbackInfo ci) {
        pool.party.feral.module.impl.player.KeepInventory.onServerForcedClose(
                ((pool.party.feral.mixin.impl.accessor.IAccessorCloseInventoryMenuS2C) packet).getWindowId());
    }

    @Inject(
            method = "handleEntityData",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/network/PacketUtils;ensureOnSameThread(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/handler/PacketHandler;Lnet/minecraft/util/BlockableEventLoop;)V",
                            shift = At.Shift.AFTER))
    private void feral$onEntityMetadata(
            net.minecraft.network.packet.s2c.play.EntityDataS2CPacket packet, CallbackInfo ci) {
        java.util.List<net.minecraft.entity.data.SyncedData.Entry> entries = packet.getDataEntries();
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (entries == null || entries.isEmpty() || mc.world == null) {
            return;
        }
        if (!(mc.world.getEntity(packet.getId()) instanceof net.minecraft.entity.living.ArmorStandEntity)) {
            return;
        }

        for (net.minecraft.entity.data.SyncedData.Entry entry : new java.util.ArrayList<>(entries)) {
            // Data id 2 with type 4 (string) is the custom name.
            if (entry != null && entry.getType() == 4 && entry.getId() == 2 && entry.getValue() instanceof String) {
                String name = pool.party.feral.utility.zombies.ZombiesLanguage.clean((String) entry.getValue());
                pool.party.feral.helper.zombies.ZombiesPowerupHelper.onArmorStandName(name, packet.getId());
            }
        }
    }
}
