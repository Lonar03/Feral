package pool.party.feral.mixin.impl.client;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.options.GameOptions;
import net.minecraft.entity.living.player.PlayerInventory;
import net.minecraft.network.packet.c2s.play.ArmSwingC2SPacket;
import net.minecraft.world.HitResult;
import org.lwjgl.input.Keyboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.At.Shift;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pool.party.feral.Feral;
import pool.party.feral.clickgui.IncomingZoneEditor;
import pool.party.feral.event.ClickMouseEvent;
import pool.party.feral.event.GameTickEvent;
import pool.party.feral.event.GuiUpdateEvent;
import pool.party.feral.event.KeyEvent;
import pool.party.feral.event.PostMouseSelectionEvent;
import pool.party.feral.event.PostRightClickMouseEvent;
import pool.party.feral.event.PreAttackEvent;
import pool.party.feral.event.PreInputEvent;
import pool.party.feral.event.PrePlayerInteractEvent;
import pool.party.feral.event.PreSlotScrollEvent;
import pool.party.feral.event.RightClickDelayTickEvent;
import pool.party.feral.event.RightClickMouseEvent;
import pool.party.feral.event.RunGameLoopEvent;
import pool.party.feral.event.SlotUpdateEvent;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.player.BedAura;
import pool.party.feral.module.impl.player.FastMine;
import pool.party.feral.module.impl.render.Freelook;
import pool.party.feral.platform.ornithe.ForgeEvents;

@Mixin(Minecraft.class)
public class MixinMinecraft {
    @Inject(method = "shutdown", at = @At("HEAD"))
    private void feral$saveProfilesOnShutdown(CallbackInfo ci) {
        if (Feral.profileManager != null) {
            Feral.profileManager.saveOnShutdown();
        }
    }

    @Inject(
            method = "tick",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/render/GameRenderer;pick(F)V",
                            shift = Shift.BEFORE))
    public void onBeforeGetMouseOver(CallbackInfo ci) {
        RotationHelper.get().updateServerRotations();
    }

    @Inject(
            method = "tick",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/render/GameRenderer;pick(F)V",
                            shift = Shift.AFTER))
    public void onRunTickMouseOver(CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new PostMouseSelectionEvent());
    }

    @Inject(
            method = "tick",
            at =
                    @At(
                            value = "FIELD",
                            opcode = 180,
                            target =
                                    "Lnet/minecraft/client/options/GameOptions;chatVisibility:Lnet/minecraft/entity/living/player/PlayerEntity$ChatVisibility;"))
    private void injectBeforeChatVisibility(CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new PrePlayerInteractEvent());
    }

    @Inject(
            method = "tick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;handleGuiKeyBindings()V"))
    private void injectBeforeDispatchKeypresses(CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new KeyEvent(
                Keyboard.getKeyName(Keyboard.getEventKey()),
                Keyboard.getEventKey(),
                Keyboard.getEventKeyState(),
                Minecraft.getInstance().screen != null));
    }

    @Inject(
            method = "tick",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/util/profiler/Profiler;swap(Ljava/lang/String;)V",
                            ordinal = 2))
    private void onRunTick(CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new PreInputEvent());
    }

    @Inject(method = "runGame", at = @At("HEAD"))
    public void onRunGameLoop(CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new RunGameLoopEvent());
    }

    @Inject(method = "doAttack", at = @At("HEAD"), cancellable = true)
    public void injectClickMouse(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        if (ModuleManager.bedDefense != null) ModuleManager.bedDefense.refreshManualPick();
        HitResult mop = mc.crosshairTarget;
        PreAttackEvent preAttack = new PreAttackEvent(mop);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(preAttack);
        if (preAttack.isCanceled()) {
            ci.cancel();
        } else {
            ForgeEvents.MinecraftForge.EVENT_BUS.post(new ClickMouseEvent());
        }
    }

    @Redirect(
            method = "doAttack",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/entity/living/player/LocalClientPlayerEntity;swingArm()V"))
    private void feral$swingAttack(LocalClientPlayerEntity player) {
        if (ModuleManager.killAura != null && ModuleManager.killAura.shouldSwingSilentlyWhileBlocking()) {
            player.networkHandler.sendPacket(new ArmSwingC2SPacket());
        } else {
            player.swingArm();
        }
    }

    @Unique
    private boolean feral$vanillaUse;

    @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;doUse()V"))
    private void feral$markVanillaUse(Minecraft client, Operation<Void> original) {
        this.feral$vanillaUse = true;
        try {
            original.call(client);
        } finally {
            this.feral$vanillaUse = false;
        }
    }

    @Inject(method = "doUse", at = @At("HEAD"), cancellable = true)
    public void injectRightClickMouse(CallbackInfo ci) {
        boolean vanillaInput = this.feral$vanillaUse;
        this.feral$vanillaUse = false;
        if (ModuleManager.bedDefense != null) ModuleManager.bedDefense.refreshManualPick();
        RightClickMouseEvent event = new RightClickMouseEvent(vanillaInput);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(event);
        if (event.isCanceled()) {
            ci.cancel();
        }
    }

    @Inject(method = "tick", at = @At("HEAD"))
    public void onRunTickStart(CallbackInfo ci) {
        if (ModuleManager.velocity != null) {
            ModuleManager.velocity.beginClientTick();
        }

        ForgeEvents.MinecraftForge.EVENT_BUS.post(new GameTickEvent());
    }

    @Inject(method = "tick", at = @At("RETURN"))
    public void onRunTickEnd(CallbackInfo ci) {
        if (ModuleManager.velocity != null) {
            ModuleManager.velocity.finishClientTick();
        }
    }

    @Inject(method = "handleMouseDown", at = @At("HEAD"), cancellable = true)
    private void feral$gateBlockAttack(boolean attack, CallbackInfo ci) {
        boolean bedAuraMining = ModuleManager.bedAura != null && ModuleManager.bedAura.isActivelyMining();
        if (!bedAuraMining && ModuleManager.waterHelper != null && ModuleManager.waterHelper.handleMining()) {
            ci.cancel();
        } else if (attack && ModuleManager.bedDefense != null) {
            ModuleManager.bedDefense.refreshManualPick();
        }
    }

    @Inject(method = "doUse", at = @At("RETURN"))
    public void postRightClickMouse(CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new PostRightClickMouseEvent());
    }

    @Inject(
            method = "tick",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/util/profiler/Profiler;push(Ljava/lang/String;)V",
                            ordinal = 0,
                            shift = Shift.BEFORE))
    public void onRunTickAfterRightClickDelay(CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new RightClickDelayTickEvent());
    }

    @WrapOperation(
            method = "tick",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;handleMouseDown(Z)V"))
    private void feral$handleMining(Minecraft client, boolean attack, Operation<Void> original) {
        // Held mining is separate from doAttack. Let vanilla release it during a rescue.
        original.call(client, attack && !ModuleManager.antiVoidUsingItems());
        BedAura bedAura = ModuleManager.bedAura;
        if (bedAura == null || !bedAura.shouldOverrideFastMine()) {
            FastMine fm = ModuleManager.fastMine;
            if (fm != null) {
                fm.tickPassiveBlockHitDecay(client);
            }
        }
    }

    @Inject(method = "openScreen(Lnet/minecraft/client/gui/screen/Screen;)V", at = @At("HEAD"))
    public void onDisplayGuiScreen(Screen guiScreen, CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        Screen previousGui = mc.screen;
        Screen setGui = guiScreen;
        boolean opened = setGui != null;
        if (!opened) {
            setGui = previousGui;
        }

        GuiUpdateEvent event = new GuiUpdateEvent(setGui, opened);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(event);
    }

    @Inject(
            method = "tick",
            at =
                    @At(
                            value = "FIELD",
                            target = "Lnet/minecraft/client/Minecraft;screen:Lnet/minecraft/client/gui/screen/Screen;",
                            opcode = org.objectweb.asm.Opcodes.GETFIELD,
                            ordinal = 0))
    private void feral$sampleGui(CallbackInfo ci) {
        ForgeEvents.MinecraftForge.EVENT_BUS.post(new GuiUpdateEvent.Sample(((Minecraft) (Object) this).screen));
    }

    @Redirect(
            method = "tick",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/entity/living/player/PlayerInventory;scrollInHotbar(I)V"))
    public void changeCurrentItem(PlayerInventory inventoryPlayer, int slot) {
        PreSlotScrollEvent event = new PreSlotScrollEvent(slot, inventoryPlayer.selectedSlot);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(event);
        if (!event.isCanceled()) {
            inventoryPlayer.scrollInHotbar(slot);
        }
    }

    @Redirect(
            method = "tick",
            at = @At(value = "FIELD", target = "Lnet/minecraft/client/options/GameOptions;perspective:I", opcode = 181))
    private void onSetThirdPersonView(GameOptions gameSettings, int value) {
        if (IncomingZoneEditor.active() != null) {
            gameSettings.perspective = 1;
        } else if (ModuleManager.freelook != null && Freelook.perspectiveToggled) {
            ModuleManager.freelook.resetPerspective();
        } else {
            gameSettings.perspective = value;
        }
    }

    @Redirect(
            method = "tick",
            at =
                    @At(
                            value = "FIELD",
                            target = "Lnet/minecraft/entity/living/player/PlayerInventory;selectedSlot:I",
                            opcode = 181))
    private void onSetCurrentItem(PlayerInventory inventoryPlayer, int slot) {
        SlotUpdateEvent e = new SlotUpdateEvent(slot);
        ForgeEvents.MinecraftForge.EVENT_BUS.post(e);
        if (!e.isCanceled()) {
            inventoryPlayer.selectedSlot = slot;
        }
    }
}
