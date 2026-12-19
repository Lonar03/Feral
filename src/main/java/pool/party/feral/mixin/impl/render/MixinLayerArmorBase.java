package pool.party.feral.mixin.impl.render;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.render.entity.LivingEntityRenderer;
import net.minecraft.client.render.entity.layer.AbstractArmorLayer;
import net.minecraft.client.render.model.Model;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.utility.GhostHandRenderState;

@Mixin(AbstractArmorLayer.class)
public abstract class MixinLayerArmorBase {
    @Shadow
    @Final
    private LivingEntityRenderer<?> parent;

    @Shadow
    private boolean hasColor;

    @WrapOperation(
            method = "renderArmor",
            at =
                    @At(
                            value = "INVOKE",
                            target =
                                    "Lnet/minecraft/client/render/model/Model;render(Lnet/minecraft/entity/Entity;FFFFFF)V"))
    private void chams$renderArmor(
            Model model,
            Entity entity,
            float limb,
            float stride,
            float age,
            float yaw,
            float pitch,
            float scale,
            Operation<Void> original) {
        if (ModuleManager.chams != null) {
            ModuleManager.chams.renderHidden(entity, model, this.parent.getModel(), scale);
        }
        original.call(model, entity, limb, stride, age, yaw, pitch, scale);
    }

    @Redirect(
            method = "renderArmor",
            at =
                    @At(
                            value = "FIELD",
                            target = "Lnet/minecraft/client/render/entity/layer/AbstractArmorLayer;hasColor:Z"))
    private boolean ghostHand$skipGlint(AbstractArmorLayer<?> layer) {
        return this.hasColor || GhostHandRenderState.isActive();
    }
}
