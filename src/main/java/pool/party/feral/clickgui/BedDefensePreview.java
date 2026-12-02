package pool.party.feral.clickgui;

import java.nio.FloatBuffer;
import net.minecraft.block.BedBlock;
import net.minecraft.block.Blocks;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.block.BlockRenderDispatcher;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.platform.Lighting;
import net.minecraft.client.render.texture.TextureAtlas;
import net.minecraft.util.math.Direction;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import pool.party.feral.module.impl.player.BedDefense.Placement;
import pool.party.feral.module.impl.player.BedDefense.Preset;

/** Hard's perspective and placement-order animation, using Ornithe's vanilla textured block models. */
final class BedDefensePreview {
    private static final FloatBuffer COLOR = BufferUtils.createFloatBuffer(16);
    private static final float PITCH = 28, START_YAW = 35;
    private static final double SIN_PITCH = Math.sin(Math.toRadians(PITCH)),
            COS_PITCH = Math.cos(Math.toRadians(PITCH));
    private static final BlockState FOOT = Blocks.BED
            .defaultState()
            .set(BedBlock.FACING, Direction.SOUTH)
            .set(BedBlock.PART, BedBlock.Part.FOOT)
            .set(BedBlock.OCCUPIED, false);
    private static final BlockState HEAD = FOOT.set(BedBlock.PART, BedBlock.Part.HEAD);

    private Preset preset;
    private int[] bounds;
    private long start, lastFrame;
    private float yaw = START_YAW, lastX;
    private boolean dragging;

    void select(Preset preset) {
        this.preset = preset;
        this.bounds = preset == null ? null : preset.previewBounds();
        this.restart();
    }

    String dimensions() {
        int[] b = this.bounds;
        return (b[3] - b[0]) + " × " + (b[4] - b[1]) + " × " + (b[5] - b[2]) + "  ·  " + this.preset.placements.size()
                + " blocks";
    }

    void restart() {
        this.start = System.nanoTime();
    }

    void beginDrag(float x) {
        this.dragging = true;
        this.lastX = x;
    }

    void endDrag(float x) {
        if (this.dragging) {
            this.drag(x);
            this.dragging = false;
        }
    }

    private void drag(float x) {
        this.yaw = (this.yaw + (x - this.lastX) * .8F) % 360;
        this.lastX = x;
    }

    // Upright bed, plus headroom for the worst-case pose during rotation and block exit.
    private static float modelScale(int[] b, float w, float h) {
        double diagonal = Math.hypot((double) b[3] - b[0], (double) b[5] - b[2]);
        double height = (double) b[4] - b[1];
        double hardScale = Math.min(38, Math.min((w - 18) / diagonal, (h - 18) / (height + diagonal * .55)));
        return (float) Math.min(
                hardScale,
                Math.min(
                        (w - 4) / (diagonal + .65),
                        (h - 6) / ((height + .95) * COS_PITCH + (diagonal + .65) * SIN_PITCH)));
    }

    void draw(float mouseX, float x, float y, float w, float h, float pixel) {
        if (this.preset == null || w <= 20 || h <= 20) {
            return;
        }
        long now = System.nanoTime();
        long elapsed = (now - this.start) / 1_000_000;
        if (this.dragging) {
            this.drag(mouseX);
        } else if (this.lastFrame != 0) {
            this.yaw = (this.yaw + Math.min(.05F, (now - this.lastFrame) / 1.0E9F) * 9) % 360;
        }
        this.lastFrame = now;
        Minecraft mc = Minecraft.getInstance();
        BlockRenderDispatcher dispatcher = mc.getBlockRenderDispatcher();
        int[] b = this.bounds;
        float scale = modelScale(b, w, h);
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        if (active < GL13.GL_TEXTURE0) {
            return;
        }
        GlStateManager.activeTexture(GL13.GL_TEXTURE0);
        int texture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        boolean textured = GL11.glIsEnabled(GL11.GL_TEXTURE_2D);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST), alpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND), cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean rescale = GL11.glIsEnabled(GL12.GL_RESCALE_NORMAL), lighting = GL11.glIsEnabled(GL11.GL_LIGHTING);
        boolean light0 = GL11.glIsEnabled(GL11.GL_LIGHT0), light1 = GL11.glIsEnabled(GL11.GL_LIGHT1);
        boolean material = GL11.glIsEnabled(GL11.GL_COLOR_MATERIAL);
        boolean writeDepth = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        int shade = GL11.glGetInteger(GL11.GL_SHADE_MODEL);
        int materialFace = GL11.glGetInteger(GL11.GL_COLOR_MATERIAL_FACE);
        int materialMode = GL11.glGetInteger(GL11.GL_COLOR_MATERIAL_PARAMETER);
        int src = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), dst = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        int srcA = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), dstA = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);
        COLOR.clear();
        GL11.glGetFloat(GL11.GL_CURRENT_COLOR, COLOR);

        GL11.glPushAttrib(GL11.GL_CURRENT_BIT
                | GL11.GL_ENABLE_BIT
                | GL11.GL_DEPTH_BUFFER_BIT
                | GL11.GL_COLOR_BUFFER_BIT
                | GL11.GL_LIGHTING_BIT
                | GL11.GL_SCISSOR_BIT
                | GL11.GL_TEXTURE_BIT);
        GlStateManager.pushMatrix();
        try {
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            int left = Math.round(x * pixel), right = Math.round((x + w) * pixel);
            int top = Math.round(y * pixel), bottom = Math.round((y + h) * pixel);
            GL11.glScissor(left, mc.height - bottom, Math.max(0, right - left), Math.max(0, bottom - top));
            GlStateManager.depthMask(true);
            GlStateManager.clear(GL11.GL_DEPTH_BUFFER_BIT);
            GlStateManager.enableDepthTest();
            GlStateManager.enableAlphaTest();
            GlStateManager.enableBlend();
            GlStateManager.blendFuncSeparate(770, 771, 1, 0);
            GlStateManager.enableRescaleNormal();
            GlStateManager.enableCull();
            Lighting.turnOn();
            GlStateManager.enableTexture();
            mc.getTextureManager().bind(TextureAtlas.BLOCKS_LOCATION);

            GlStateManager.translatef(x + w / 2, y + h / 2 + 1, 150);
            GlStateManager.scalef(scale, -scale, scale);
            GlStateManager.rotatef(PITCH, 1, 0, 0);
            GlStateManager.rotatef(this.yaw, 0, 1, 0);
            GlStateManager.translatef(-(b[3] + b[0]) / 2F, -(b[4] + b[1]) / 2F, -(b[5] + b[2]) / 2F);
            block(dispatcher, FOOT, 0, 0, 0, 1, 0, 0);
            block(dispatcher, HEAD, 0, 0, 1, 1, 0, 0);
            this.drawPlacements(dispatcher, elapsed);
        } finally {
            Lighting.turnOff();
            restore(lighting, GlStateManager::enableLighting, GlStateManager::disableLighting);
            restore(light0, () -> GlStateManager.enableLight(0), () -> GlStateManager.disableLight(0));
            restore(light1, () -> GlStateManager.enableLight(1), () -> GlStateManager.disableLight(1));
            restore(material, GlStateManager::enableColorMaterial, GlStateManager::disableColorMaterial);
            GlStateManager.colorMaterial(materialFace, materialMode);
            GlStateManager.shadeModel(shade);
            restore(cull, GlStateManager::enableCull, GlStateManager::disableCull);
            restore(rescale, GlStateManager::enableRescaleNormal, GlStateManager::disableRescaleNormal);
            restore(depth, GlStateManager::enableDepthTest, GlStateManager::disableDepthTest);
            restore(alpha, GlStateManager::enableAlphaTest, GlStateManager::disableAlphaTest);
            restore(blend, GlStateManager::enableBlend, GlStateManager::disableBlend);
            GlStateManager.depthMask(writeDepth);
            GlStateManager.blendFuncSeparate(src, dst, srcA, dstA);
            GlStateManager.activeTexture(GL13.GL_TEXTURE0);
            restore(textured, GlStateManager::enableTexture, GlStateManager::disableTexture);
            GlStateManager.bindTexture(texture);
            GlStateManager.popMatrix();
            GL11.glPopAttrib();
            // The attribute stack was captured on texture unit zero.
            GlStateManager.activeTexture(GL13.GL_TEXTURE0);
            GlStateManager.activeTexture(active);
            GlStateManager.clearColor();
            GlStateManager.color4f(COLOR.get(0), COLOR.get(1), COLOR.get(2), COLOR.get(3));
        }
    }

    private static void restore(boolean enabled, Runnable enable, Runnable disable) {
        (enabled ? enable : disable).run();
    }

    private void drawPlacements(BlockRenderDispatcher dispatcher, long elapsed) {
        int count = this.preset.placements.size();
        long in = Math.max(650, Math.min(3200, count * 120L));
        long out = Math.max(400, Math.min(1600, count * 55L));
        long t = elapsed % (in + out + 2100);
        if (t >= in + 1800 + out) {
            return;
        }
        for (int i = 0; i < count; ++i) {
            float size = 1, rise = 0, spin = 0;
            if (t < in) {
                float progress = (float) t * count / in - i;
                if (progress <= 0) break;
                if (progress < 1) {
                    size = 1 - (float) Math.pow(1 - progress, 3) + (float) Math.sin(progress * Math.PI) * .12F;
                }
            } else if (t >= in + 1800) {
                float progress = (float) (t - in - 1800) * count / out - (count - 1 - i);
                if (progress >= 1) break;
                if (progress > 0) {
                    size = 1 - progress * progress;
                    rise = progress * .35F;
                    spin = ((i & 1) == 0 ? 1 : -1) * progress * 35;
                }
            }
            Placement p = this.preset.placements.get(i);
            block(dispatcher, p.previewState(), p.x, p.y, p.z, size, rise, spin);
        }
    }

    private static void block(
            BlockRenderDispatcher dispatcher,
            BlockState state,
            float x,
            float y,
            float z,
            float scale,
            float rise,
            float spin) {
        int type = state.getBlock().getRenderType();
        if (type != 2 && type != 3) {
            return;
        }
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translatef(x + .5F, y + .5F + rise, z + .5F);
            GlStateManager.rotatef(spin, .35F, 1, .2F);
            GlStateManager.scalef(scale, scale, scale);
            GlStateManager.translatef(-.5F, -.5F, -.5F);
            if (type == 3) {
                GlStateManager.rotatef(-90, 0, 1, 0);
                dispatcher.getModelRenderer().render(dispatcher.getModelShaper().getModel(state), state, 1, true);
            } else {
                dispatcher.renderAsItem(state, 1);
                Minecraft.getInstance().getTextureManager().bind(TextureAtlas.BLOCKS_LOCATION);
            }
        } finally {
            GlStateManager.popMatrix();
        }
    }
}
