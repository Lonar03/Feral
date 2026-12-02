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
    private void feral$keepInventoryOnKey(char typedChar, int keyCode, CallbackInfo ci) {
        if (ModuleManager.keepInventory != null
                && ModuleManager.keepInventory.handleCloseKey((InventoryMenuScreen) (Object) this, keyCode)) {
            ci.cancel();
        }
    }
}
