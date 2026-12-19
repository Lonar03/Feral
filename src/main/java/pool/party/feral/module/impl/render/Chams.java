package pool.party.feral.module.impl.render;

import java.util.HashSet;
import net.minecraft.client.render.model.Model;
import net.minecraft.client.render.model.entity.HumanoidModel;
import net.minecraft.client.render.model.entity.PlayerModel;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.player.PlayerEntity;
import org.lwjgl.opengl.EXTBlendColor;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import pool.party.feral.module.Module;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.FrozenPlayerRenderer;

public class Chams extends Module {
    private final SliderSetting opacity = new SliderSetting("Opacity", "%", 50, 0, 100, 1);
    private ButtonSetting ignoreBots;
    private ButtonSetting renderSelf;
    private ButtonSetting hidePlayers;
    private final HashSet<Entity> renderingPlayers = new HashSet<>();
    private boolean offsetActive;

    public Chams() {
        super("Chams", Module.category.render, 0);
        this.liteModule = true;
        this.registerSetting(this.opacity);
        this.registerSetting(this.ignoreBots = new ButtonSetting("Ignore bots", false));
        this.registerSetting(this.hidePlayers = new ButtonSetting("Hide players", false));
        this.registerSetting(this.renderSelf = new ButtonSetting("Render self", false));
    }

    public boolean shouldRenderThroughWalls(Entity entity) {
        if (this.isEnabled() && this.opacity.getInput() > 0 && entity instanceof PlayerEntity) {
            if (entity == mc.player) {
                if (!this.renderSelf.isToggled() || mc.screen != null) {
                    return false;
                }
            } else if (this.hidePlayers.isToggled()) {
                return false;
            }

            return !this.ignoreBots.isToggled() || !AntiBot.isBot(entity);
        } else {
            return false;
        }
    }

    public boolean isRenderingThroughWalls() {
        return !this.renderingPlayers.isEmpty();
    }

    public void renderHidden(Entity entity, Model layer, Model player, float scale) {
        if (this.renderingPlayers.isEmpty()
                || this.offsetActive
                || !this.renderingPlayers.contains(entity)
                || !(player instanceof PlayerModel)
                || !(layer instanceof HumanoidModel)
                || layer.isBaby
                || PlayerESP.renderingOutlinePass
                || MobESP.renderingOutlinePass
                || FrozenPlayerRenderer.isRendering(entity)) return;

        // The player is already posed before renderModel. Armor normally poses itself inside render().
        HumanoidModel model = (HumanoidModel) layer;
        if (layer != player) copyArmorPose((PlayerModel) player, model);
        boolean sneaking = entity.isSneaking();
        if (sneaking) GlStateManager.pushMatrix();
        try {
            if (sneaking) GlStateManager.translatef(0, 0.2F, 0);
            this.drawHiddenParts(model, scale);
        } finally {
            if (sneaking) GlStateManager.popMatrix();
        }
    }

    private static void copyArmorPose(PlayerModel player, HumanoidModel armor) {
        // Slim skins have different shoulder heights. Keep the armor's own pivots.
        float leftY = armor.leftArm.y, rightY = armor.rightArm.y;
        Model.copyRotation(player.head, armor.head);
        Model.copyRotation(player.hat, armor.hat);
        Model.copyRotation(player.body, armor.body);
        Model.copyRotation(player.rightArm, armor.rightArm);
        Model.copyRotation(player.leftArm, armor.leftArm);
        Model.copyRotation(player.rightLeg, armor.rightLeg);
        Model.copyRotation(player.leftLeg, armor.leftLeg);
        armor.leftArm.y = leftY;
        armor.rightArm.y = rightY;
    }

    private void drawHiddenParts(HumanoidModel model, float scale) {
        // Compare against the scene without changing its depth for the normal player pass.
        GL11.glPushAttrib(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_POLYGON_BIT);
        try {
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glDepthFunc(GL11.GL_GREATER);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_CULL_FACE);
            GL11.glCullFace(GL11.GL_BACK);
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendColor(0, 0, 0, (float) (this.opacity.getInput() / 100));
            GL11.glBlendFunc(EXTBlendColor.GL_CONSTANT_ALPHA_EXT, EXTBlendColor.GL_ONE_MINUS_CONSTANT_ALPHA_EXT);
            model.head.render(scale);
            model.body.render(scale);
            model.rightArm.render(scale);
            model.leftArm.render(scale);
            model.rightLeg.render(scale);
            model.leftLeg.render(scale);
            model.hat.render(scale);
            if (model instanceof PlayerModel) {
                PlayerModel player = (PlayerModel) model;
                player.leftPants.render(scale);
                player.rightPants.render(scale);
                player.leftSleeve.render(scale);
                player.rightSleeve.render(scale);
                player.jacket.render(scale);
            }
        } finally {
            GL11.glPopAttrib();
        }
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onPreRender(ForgeEvents.RenderPlayerEvent.Pre e) {
        Entity entity = e.entity;
        if (entity != mc.player && this.hidePlayers.isToggled()) {
            e.setCanceled(true);
        } else if (!e.isCanceled() && this.shouldRenderThroughWalls(entity)) {
            this.renderingPlayers.add(entity);
            if (!this.offsetActive && this.opacity.getInput() >= 100) {
                this.offsetActive = true;
                GL11.glPushAttrib(GL11.GL_POLYGON_BIT);
                GL11.glEnable(GL11.GL_POLYGON_OFFSET_FILL);
                GL11.glPolygonOffset(1.0F, -4000000.0F);
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onPostRender(ForgeEvents.RenderPlayerEvent.Post e) {
        if (this.renderingPlayers.remove(e.entity) && this.renderingPlayers.isEmpty()) {
            this.resetPolygonOffset();
        }
    }

    private void resetPolygonOffset() {
        if (this.offsetActive) {
            GL11.glPopAttrib();
            this.offsetActive = false;
        }
    }

    @Override
    public void onDisable() {
        if (this.isRenderingThroughWalls()) {
            this.renderingPlayers.clear();
            this.resetPolygonOffset();
        }
    }
}
