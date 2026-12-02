package pool.party.feral.mixin.impl.ornithe;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.Culler;
import net.minecraft.client.render.GameRenderer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import pool.party.feral.clickgui.IncomingZoneEditor;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.combat.AimAssist;
import pool.party.feral.module.impl.render.Freelook;

@Mixin(GameRenderer.class)
public abstract class MixinOrnitheCamera {
    @WrapMethod(method = "transformCamera")
    private void feral$editorCameraTransform(float partialTicks, Operation<Void> original) {
        try (IncomingZoneEditor.CameraAngles ignored = IncomingZoneEditor.swapCameraAngles()) {
            original.call(partialTicks);
        }
    }

    @ModifyExpressionValue(
            method = "transformCamera",
            at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;yaw:F"),
            require = 1)
    private float freelookRotationYaw(float original) {
        IncomingZoneEditor editor = IncomingZoneEditor.active();
        if (editor != null) return editor.cameraYaw();
        if (ModuleManager.freelook != null && ModuleManager.freelook.isEnabled() && Freelook.perspectiveToggled) {
            return Freelook.cameraYaw;
        }

        AimAssist aimAssist = ModuleManager.aimAssist;
        return aimAssist != null && aimAssist.isDetachedCameraActive() ? aimAssist.getCameraYaw() : original;
    }

    @ModifyExpressionValue(
            method = "transformCamera",
            at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;lastYaw:F"),
            require = 1)
    private float freelookPrevRotationYaw(float original) {
        IncomingZoneEditor editor = IncomingZoneEditor.active();
        if (editor != null) return editor.cameraYaw();
        if (ModuleManager.freelook != null && ModuleManager.freelook.isEnabled() && Freelook.perspectiveToggled) {
            return Freelook.cameraYaw;
        }

        AimAssist aimAssist = ModuleManager.aimAssist;
        return aimAssist != null && aimAssist.isDetachedCameraActive() ? aimAssist.getPrevCameraYaw() : original;
    }

    @ModifyExpressionValue(
            method = "transformCamera",
            at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;pitch:F"),
            require = 1)
    private float freelookRotationPitch(float original) {
        IncomingZoneEditor editor = IncomingZoneEditor.active();
        if (editor != null) return editor.cameraPitch();
        if (ModuleManager.freelook != null && ModuleManager.freelook.isEnabled() && Freelook.perspectiveToggled) {
            return Freelook.cameraPitch;
        }

        AimAssist aimAssist = ModuleManager.aimAssist;
        return aimAssist != null && aimAssist.isDetachedCameraActive() ? aimAssist.getCameraPitch() : original;
    }

    @ModifyExpressionValue(
            method = "transformCamera",
            at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;lastPitch:F"),
            require = 1)
    private float freelookPrevRotationPitch(float original) {
        IncomingZoneEditor editor = IncomingZoneEditor.active();
        if (editor != null) return editor.cameraPitch();
        if (ModuleManager.freelook != null && ModuleManager.freelook.isEnabled() && Freelook.perspectiveToggled) {
            return Freelook.cameraPitch;
        }

        AimAssist aimAssist = ModuleManager.aimAssist;
        return aimAssist != null && aimAssist.isDetachedCameraActive() ? aimAssist.getPrevCameraPitch() : original;
    }

    @Mixin(Camera.class)
    public static class ActiveRenderInfo {
        @WrapMethod(method = "setup")
        private static void feral$editorCameraSetup(PlayerEntity player, boolean reversed, Operation<Void> original) {
            try (IncomingZoneEditor.CameraAngles ignored = IncomingZoneEditor.swapCameraAngles()) {
                original.call(player, reversed);
            }
        }

        @ModifyExpressionValue(
                method = "setup",
                at = @At(value = "FIELD", target = "Lnet/minecraft/entity/living/player/PlayerEntity;yaw:F"),
                require = 1)
        private static float redirectRotationYaw(float original) {
            IncomingZoneEditor editor = IncomingZoneEditor.active();
            if (editor != null) return editor.cameraYaw();
            if (ModuleManager.freelook != null && ModuleManager.freelook.isEnabled() && Freelook.perspectiveToggled) {
                return Freelook.cameraYaw;
            }

            AimAssist aimAssist = ModuleManager.aimAssist;
            return aimAssist != null && aimAssist.isDetachedCameraActive() ? aimAssist.getCameraYaw() : original;
        }

        @ModifyExpressionValue(
                method = "setup",
                at = @At(value = "FIELD", target = "Lnet/minecraft/entity/living/player/PlayerEntity;pitch:F"),
                require = 1)
        private static float redirectRotationPitch(float original) {
            IncomingZoneEditor editor = IncomingZoneEditor.active();
            if (editor != null) return editor.cameraPitch();
            if (ModuleManager.freelook != null && ModuleManager.freelook.isEnabled() && Freelook.perspectiveToggled) {
                return Freelook.cameraPitch;
            }

            AimAssist aimAssist = ModuleManager.aimAssist;
            return aimAssist != null && aimAssist.isDetachedCameraActive() ? aimAssist.getCameraPitch() : original;
        }
    }

    @Mixin(net.minecraft.client.render.world.WorldRenderer.class)
    public static class WorldRenderer {
        @Shadow
        private Minecraft minecraft;

        @WrapMethod(method = "setupRender")
        private void feral$editorTerrainCamera(
                Entity entity, double tick, Culler culler, int frame, boolean spectator, Operation<Void> original) {
            try (IncomingZoneEditor.CameraAngles ignored = IncomingZoneEditor.swapCameraAngles()) {
                original.call(entity, tick, culler, frame, spectator);
            }
        }

        @Unique
        private boolean feral$isFreelookActive() {
            return ModuleManager.freelook != null && ModuleManager.freelook.isEnabled() && Freelook.perspectiveToggled;
        }

        @Unique
        private boolean feral$isDetachedAimCameraActive() {
            return ModuleManager.aimAssist != null && ModuleManager.aimAssist.isDetachedCameraActive();
        }

        @ModifyExpressionValue(
                method = {"setupRender", "getLookVector"},
                at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;pitch:F"),
                require = 1)
        private float feral$setupTerrainRotationPitch(float original, Entity entity) {
            IncomingZoneEditor editor = entity == this.minecraft.getCamera() ? IncomingZoneEditor.active() : null;
            if (editor != null) return editor.cameraPitch();
            if (entity == this.minecraft.getCamera() && this.feral$isFreelookActive()) {
                return Freelook.cameraPitch;
            } else {
                return entity == this.minecraft.getCamera() && this.feral$isDetachedAimCameraActive()
                        ? ModuleManager.aimAssist.getCameraPitch()
                        : original;
            }
        }

        @ModifyExpressionValue(
                method = {"setupRender", "getLookVector"},
                at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;yaw:F"),
                require = 1)
        private float feral$setupTerrainRotationYaw(float original, Entity entity) {
            IncomingZoneEditor editor = entity == this.minecraft.getCamera() ? IncomingZoneEditor.active() : null;
            if (editor != null) return editor.cameraYaw();
            if (entity == this.minecraft.getCamera() && this.feral$isFreelookActive()) {
                return Freelook.cameraYaw;
            } else {
                return entity == this.minecraft.getCamera() && this.feral$isDetachedAimCameraActive()
                        ? ModuleManager.aimAssist.getCameraYaw()
                        : original;
            }
        }

        @ModifyExpressionValue(
                method = "getLookVector",
                at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;lastYaw:F"),
                require = 1)
        private float feral$viewVectorPrevYaw(float original, Entity entity) {
            IncomingZoneEditor editor = entity == this.minecraft.getCamera() ? IncomingZoneEditor.active() : null;
            if (editor != null) return editor.cameraYaw();
            if (entity == this.minecraft.getCamera() && this.feral$isFreelookActive()) {
                return Freelook.cameraYaw;
            } else {
                return entity == this.minecraft.getCamera() && this.feral$isDetachedAimCameraActive()
                        ? ModuleManager.aimAssist.getCameraYaw()
                        : original;
            }
        }

        @ModifyExpressionValue(
                method = "getLookVector",
                at = @At(value = "FIELD", target = "Lnet/minecraft/entity/Entity;lastPitch:F"),
                require = 1)
        private float feral$viewVectorPrevPitch(float original, Entity entity) {
            IncomingZoneEditor editor = entity == this.minecraft.getCamera() ? IncomingZoneEditor.active() : null;
            if (editor != null) return editor.cameraPitch();
            if (entity == this.minecraft.getCamera() && this.feral$isFreelookActive()) {
                return Freelook.cameraPitch;
            } else {
                return entity == this.minecraft.getCamera() && this.feral$isDetachedAimCameraActive()
                        ? ModuleManager.aimAssist.getCameraPitch()
                        : original;
            }
        }
    }
}
