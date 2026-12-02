package pool.party.feral.utility;

import java.nio.FloatBuffer;
import java.util.EnumSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.entity.living.player.RemoteClientPlayerEntity;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.model.PlayerModelPart;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.resource.Identifier;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import pool.party.feral.mixin.impl.accessor.IAccessorRenderManager;
import pool.party.feral.platform.ClientPlatform;

/** Captures and draws an unticked player pose without adding an entity to the world. */
public final class FrozenPlayerRenderer {
    private static final float BODY_OPACITY = .48F;
    private static final FloatBuffer VALUES = BufferUtils.createFloatBuffer(16);
    private static RemoteClientPlayerEntity rendering;

    private FrozenPlayerRenderer() {}

    public static RemoteClientPlayerEntity capture(LocalClientPlayerEntity player, SimulatedPlayer pose) {
        Vec3d pos = pose.getPos();
        Identifier skin = player.getSkinTextureLocation();
        String model = player.getModelType();
        EnumSet<PlayerModelPart> parts = EnumSet.noneOf(PlayerModelPart.class);
        for (PlayerModelPart part : PlayerModelPart.values()) {
            if (part != PlayerModelPart.CAPE && player.isModelPartVisible(part)) parts.add(part);
        }
        RemoteClientPlayerEntity ghost = new RemoteClientPlayerEntity(player.world, player.getGameProfile()) {
            @Override
            public Identifier getSkinTextureLocation() {
                return skin;
            }

            @Override
            public Identifier getCapeTextureLocation() {
                return null;
            }

            @Override
            public String getModelType() {
                return model;
            }

            @Override
            public boolean isModelPartVisible(PlayerModelPart part) {
                return parts.contains(part);
            }
        };
        ghost.setPositionAndAngles(pos.x, pos.y, pos.z, pose.rotationYaw, pose.rotationPitch);
        ghost.lastYaw = ghost.lastHeadYaw = ghost.headYaw = pose.rotationYaw;
        ghost.lastPitch = pose.rotationPitch;
        ghost.lastBodyYaw = ghost.bodyYaw = bodyYaw(pose);
        ghost.setSneaking(player.isSneaking());
        ghost.setSprinting(pose.isSprinting());
        for (int slot = 0; slot < 5; slot++) {
            ItemStack equipment = player.getEquipment(slot);
            ghost.setEquipment(slot, equipment == null ? null : equipment.copy());
        }
        return ghost;
    }

    private static float bodyYaw(SimulatedPlayer simulation) {
        float yaw = simulation.rotationYaw;
        if (Math.hypot(simulation.motionX, simulation.motionZ) < .005) return yaw;
        float heading = (float) Math.toDegrees(Math.atan2(-simulation.motionX, simulation.motionZ));
        float offset = MathHelper.wrapDegrees(heading - yaw);
        if (Math.abs(offset) > 90) offset = MathHelper.wrapDegrees(offset + 180);
        return yaw + MathHelper.clamp(offset, -75, 75);
    }

    public static void render(RemoteClientPlayerEntity ghost, float partialTicks) {
        Minecraft mc = Minecraft.getInstance();
        if (ghost == null || mc.player == null || mc.world == null || rendering != null) return;
        EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
        IAccessorRenderManager position = (IAccessorRenderManager) dispatcher;
        boolean shadows = dispatcher.shouldRenderShadow();
        float lightX = ClientPlatform.lastBrightnessX(), lightY = ClientPlatform.lastBrightnessY();
        rendering = ghost;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        try {
            dispatcher.setRenderShadow(false);
            dispatcher.render(
                    ghost,
                    ghost.x - position.getRenderPosX(),
                    ghost.y - position.getRenderPosY(),
                    ghost.z - position.getRenderPosZ(),
                    ghost.yaw,
                    partialTicks,
                    true);
        } finally {
            dispatcher.setRenderShadow(shadows);
            rendering = null;
            GL11.glPopAttrib();
            syncStateManager();
            GLX.multiTexCoord2f(GLX.GL_TEXTURE1, lightX, lightY);
        }
    }

    public static boolean isRendering(Entity entity) {
        return rendering == entity && rendering != null;
    }

    /** Skin binding and layer rendering stay outside this raw-GL scope. */
    public static void renderBody(Runnable draw) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT
                | GL11.GL_COLOR_BUFFER_BIT
                | GL11.GL_CURRENT_BIT
                | GL11.GL_DEPTH_BUFFER_BIT
                | GL11.GL_LIGHTING_BIT);
        try {
            GL11.glEnable(GL11.GL_BLEND);
            GL14.glBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, 1.0F / 255.0F);
            GL11.glDepthMask(false);
            GL11.glEnable(GL11.GL_COLOR_MATERIAL);
            GL11.glColorMaterial(GL11.GL_FRONT_AND_BACK, GL11.GL_AMBIENT_AND_DIFFUSE);
            GL11.glEnable(GL11.GL_DEPTH_TEST);
            GL11.glColor4f(1, 1, 1, BODY_OPACITY);
            draw.run();
        } finally {
            // The player model only transforms and draws its parts; it doesn't cache these attributes.
            GL11.glPopAttrib();
        }
    }

    private static void syncTextureState() {
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        for (int unit = GL13.GL_TEXTURE0; unit <= GL13.GL_TEXTURE2; unit++) {
            GlStateManager.activeTexture(unit);
            // The cache may already say this unit is active after glPopAttrib.
            GL13.glActiveTexture(unit);
            int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            syncToggle(GL11.GL_TEXTURE_2D, GlStateManager::enableTexture, GlStateManager::disableTexture);
            GlStateManager.bindTexture(texture);
        }
        GlStateManager.activeTexture(active);
        GL13.glActiveTexture(active);
    }

    /** The full renderer uses GlStateManager; glPopAttrib only restores the driver. */
    private static void syncStateManager() {
        syncTextureState();
        syncToggle(GL11.GL_BLEND, GlStateManager::enableBlend, GlStateManager::disableBlend);
        GlStateManager.blendFuncSeparate(
                GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), GL11.glGetInteger(GL14.GL_BLEND_DST_RGB),
                GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA));
        syncToggle(GL11.GL_ALPHA_TEST, GlStateManager::enableAlphaTest, GlStateManager::disableAlphaTest);
        GL11.glGetFloat(GL11.GL_ALPHA_TEST_REF, VALUES);
        GlStateManager.alphaFunc(GL11.glGetInteger(GL11.GL_ALPHA_TEST_FUNC), VALUES.get(0));
        syncToggle(GL11.GL_DEPTH_TEST, GlStateManager::enableDepthTest, GlStateManager::disableDepthTest);
        GlStateManager.depthMask(GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK));
        GlStateManager.depthFunc(GL11.glGetInteger(GL11.GL_DEPTH_FUNC));
        syncToggle(GL11.GL_LIGHTING, GlStateManager::enableLighting, GlStateManager::disableLighting);
        syncToggle(GL11.GL_COLOR_MATERIAL, GlStateManager::enableColorMaterial, GlStateManager::disableColorMaterial);
        GlStateManager.colorMaterial(
                GL11.glGetInteger(GL11.GL_COLOR_MATERIAL_FACE), GL11.glGetInteger(GL11.GL_COLOR_MATERIAL_PARAMETER));
        syncToggle(GL11.GL_CULL_FACE, GlStateManager::enableCull, GlStateManager::disableCull);
        GlStateManager.cullFace(GL11.glGetInteger(GL11.GL_CULL_FACE_MODE));
        syncToggle(GL12.GL_RESCALE_NORMAL, GlStateManager::enableRescaleNormal, GlStateManager::disableRescaleNormal);
        syncToggle(GL11.GL_NORMALIZE, GlStateManager::enableNormalize, GlStateManager::disableNormalize);
        syncToggle(GL11.GL_FOG, GlStateManager::enableFog, GlStateManager::disableFog);
        GL11.glGetFloat(GL11.GL_CURRENT_COLOR, VALUES);
        GlStateManager.clearColor();
        GlStateManager.color4f(VALUES.get(0), VALUES.get(1), VALUES.get(2), VALUES.get(3));
    }

    private static void syncToggle(int capability, Runnable enable, Runnable disable) {
        (GL11.glIsEnabled(capability) ? enable : disable).run();
    }
}
