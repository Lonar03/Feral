package pool.party.feral.mixin.impl.ornithe;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import pool.party.feral.clickgui.IncomingZoneEditor;

@Pseudo
@Mixin(targets = "eu.midnightdust.blur.BlurRenderer", remap = false)
public abstract class OrnitheGuiBlurHooks {
    // Let Legacy GUI Blur run its own shader and fade cleanup on entering the world-space editor.
    @ModifyExpressionValue(
            method = {"render()V", "renderBackground"},
            at = @At(value = "FIELD", target = "Leu/midnightdust/blur/BlurConfig;enabled:Z", remap = false),
            remap = false,
            require = 0)
    private static boolean feral$keepIncomingZoneSharp(boolean enabled) {
        return enabled && !(Minecraft.getInstance().screen instanceof IncomingZoneEditor);
    }
}
