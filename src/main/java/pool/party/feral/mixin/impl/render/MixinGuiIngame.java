package pool.party.feral.mixin.impl.render;

import net.minecraft.client.gui.GameGui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pool.party.feral.helper.LocrawHelper;
import pool.party.feral.helper.zombies.ZombiesGameHelper;
import pool.party.feral.utility.Utils;

@Mixin(GameGui.class)
public abstract class MixinGuiIngame {
    @Inject(method = "setTitles", at = @At("RETURN"))
    private void feral$onDisplayTitle(
            String title, String subTitle, int fadeIn, int stay, int fadeOut, CallbackInfo ci) {
        if (title == null) {
            return;
        }
        try {
            LocrawHelper.readGameMessage(Utils.stripColor(title).trim());
            ZombiesGameHelper.onTitle(title);
        } catch (Exception ignored) {
            // A malformed title must never break the HUD.
        }
    }
}
