package pool.party.feral.mixin.impl.render;

import net.minecraft.client.gui.screen.game.inventory.InventoryMenuScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pool.party.feral.module.ModuleManager;

@Mixin(InventoryMenuScreen.class)
public class MixinGuiContainer {
    @Inject(
            method = "keyPressed",
            at =
                    @At(
                            value = "INVOKE",
                            target = "Lnet/minecraft/client/entity/living/player/LocalClientPlayerEntity;closeMenu()V"),
            cancellable = true)
    private void feral$handleInventoryCloseKey(char typedChar, int keyCode, CallbackInfo ci) {
        InventoryMenuScreen screen = (InventoryMenuScreen) (Object) this;
        if (ModuleManager.keepInventory != null && ModuleManager.keepInventory.handleCloseKey(screen, keyCode)) {
            ci.cancel();
        } else if (ModuleManager.invWalk != null && ModuleManager.invWalk.handleCloseKey(screen, keyCode)) {
            ci.cancel();
        }
    }
}
