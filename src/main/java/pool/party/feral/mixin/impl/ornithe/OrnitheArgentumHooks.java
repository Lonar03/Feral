package pool.party.feral.mixin.impl.ornithe;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import pool.party.feral.clickgui.IncomingZoneEditor;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.AimAssist;
import pool.party.feral.module.impl.render.Chams;
import pool.party.feral.module.impl.render.Freelook;

public final class OrnitheArgentumHooks {
    private OrnitheArgentumHooks() {}

    @Pseudo
    @Mixin(targets = "dev/rdh/argentum/impl/render/entity/instancing/EntityInstancing", remap = false)
    public static class EntityInstancing {
        @Inject(method = "beginEntity", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
        private void feral$drawChamsImmediately(CallbackInfoReturnable<Object> cir) {
            Chams chams = ModuleManager.chams;
            if (chams != null && chams.isRenderingThroughWalls()) {
                cir.setReturnValue(null);
            }
        }
    }

    @Pseudo
    @Mixin(targets = "dev/rdh/argentum/impl/render/terrain/ArgentumWorldRenderer", remap = false)
    public static class EntityVisibility {
        @Inject(method = "isEntityVisible", at = @At("HEAD"), cancellable = true, remap = false, require = 0)
        private void feral$keepChamsPlayersVisible(Entity entity, CallbackInfoReturnable<Boolean> cir) {
            Chams chams = ModuleManager.chams;
            if (chams != null && chams.shouldRenderThroughWalls(entity)) {
                cir.setReturnValue(true);
            }
        }
    }

    // Argentum only re-runs its chunk visibility search when this camera state changes, and it reads the
    // view entity's rotation. Free Look turns the camera without turning the player, so without this the
    // search never runs for the new view direction and chunks behind/beside you show up late.
    @Pseudo
    @Mixin(targets = "dev/rdh/argentum/impl/render/terrain/ArgentumWorldRenderer", remap = false)
    public static class CameraState {
        @ModifyExpressionValue(
                method = "captureCameraState",
                at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;yaw:F", remap = true),
                remap = false,
                require = 0)
        private static float feral$freelookYaw(float original) {
            IncomingZoneEditor editor = IncomingZoneEditor.active();
            if (editor != null) return editor.cameraYaw();
            if (Freelook.isActive()) {
                return Freelook.cameraYaw;
            }
            AimAssist aimAssist = ModuleManager.aimAssist;
            return aimAssist != null && aimAssist.isDetachedCameraActive() ? aimAssist.getCameraYaw() : original;
        }

        @ModifyExpressionValue(
                method = "captureCameraState",
                at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;pitch:F", remap = true),
                remap = false,
                require = 0)
        private static float feral$freelookPitch(float original) {
            IncomingZoneEditor editor = IncomingZoneEditor.active();
            if (editor != null) return editor.cameraPitch();
            if (Freelook.isActive()) {
                return Freelook.cameraPitch;
            }
            AimAssist aimAssist = ModuleManager.aimAssist;
            return aimAssist != null && aimAssist.isDetachedCameraActive() ? aimAssist.getCameraPitch() : original;
        }
    }
}
