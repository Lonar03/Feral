package pool.party.feral.utility;

import net.minecraft.client.render.Window;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.entity.Entity;
import org.lwjgl.opengl.GL11;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityRenderer;
import pool.party.feral.mixin.impl.accessor.IAccessorMinecraft;
import pool.party.feral.utility.font.FeralFontRenderer;

/**
 * Draws an arrow on a circle around the crosshair that points at an entity, with its distance under it. Shared by
 * Arrows (players) and Indicators (projectiles).
 */
public final class DirectionalArrowRenderer implements IMinecraftInstance {
    /** Arrow styles, in the order of the "Arrow" slider. */
    public static final String[] STYLES = {"Chevron", "Caret", "Greater than", "Triangle"};

    private static final int STYLE_CHEVRON = 0;
    private static final int STYLE_CARET = 1;
    private static final int STYLE_GREATER_THAN = 2;
    private static final int STYLE_TRIANGLE = 3;
    private static final double CHEVRON_X = Math.sin(0.61086524F) * 9.0;
    private static final double CHEVRON_Y = Math.cos(0.61086524F) * 9.0 - 5.0;
    private static final String[] METERS = new String[301];

    private final RenderUtils.DirectionalGeometry geometry = new RenderUtils.DirectionalGeometry();
    private final RenderUtils.ProjectionContext projection = new RenderUtils.ProjectionContext();
    private final double[] projected = new double[3];
    private Window window;
    private boolean tilted;
    private float tiltAngle;
    private double verticalScale = 1.0;

    /** Capture the hooked camera once, just before the first eligible arrow in this HUD pass. */
    public void prepare(boolean tilt) {
        window = new Window(mc);
        tilted = tilt;
        try {
            if (!tilt) {
                ((IAccessorEntityRenderer) mc.gameRenderer)
                        .callSetupCameraTransform(((IAccessorMinecraft) mc).getTimer().partialTick, 0);
                RenderUtils.captureProjectionContext(projection, window.getScale());
            }
        } finally {
            mc.gameRenderer.setupGuiState();
        }
        tiltAngle =
                RenderUtils.DirectionalGeometry.tilt(tilt, tilt ? mc.getEntityRenderDispatcher().cameraPitch : 0.0F);
        verticalScale = Math.cos(Math.toRadians(tiltAngle));
    }

    /**
     * Draws the arrow (and distance) for {@code entity}. Returns false when nothing was drawn, e.g. when the entity is
     * on screen inside the circle. After a true return, {@link #x}/{@link #y} place extra things along the same ray.
     *
     * @param color ARGB color, or -1 for white
     */
    public boolean render(
            Entity entity,
            float partialTicks,
            int style,
            double radius,
            double scale,
            boolean tilt,
            int color,
            boolean renderDistance,
            FeralFontRenderer font) {
        prepare(tilt);
        return renderPrepared(entity, partialTicks, style, radius, scale, color, renderDistance, font);
    }

    /** Same placement as {@link #render}, using this pass's projection from {@link #prepare}. */
    public boolean renderPrepared(
            Entity entity,
            float partialTicks,
            int style,
            double radius,
            double scale,
            int color,
            boolean renderDistance,
            FeralFontRenderer font) {
        geometry.interpolate(entity, partialTicks);
        if (!tilted && !RenderUtils.projectTo2D(projection, geometry.x, geometry.y, geometry.z, projected))
            return false;
        geometry.direction(
                tilted,
                projected,
                window.getWidth(),
                window.getHeight(),
                tilted ? mc.getEntityRenderDispatcher().cameraYaw : 0.0F);
        if (geometry.inFrustum && geometry.hypotenuse < radius + 15.0 * scale) {
            return false;
        }

        geometry.preparePlacement(window.getWidth(), window.getHeight());
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translated(this.x(radius), this.y(radius), 0.0);
            if (tiltAngle != 0) GlStateManager.rotatef(tiltAngle, 1.0F, 0.0F, 0.0F);
            GlStateManager.rotatef((float) geometry.rotation, 0.0F, 0.0F, 1.0F);
            GlStateManager.scaled(scale, scale, scale);
            if (style == STYLE_CHEVRON) {
                drawChevron(color, scale);
            } else if (style == STYLE_CARET) {
                RenderUtils.drawFilledCaret(10.0 / window.getScale(), color);
            } else if (style == STYLE_GREATER_THAN) {
                GlStateManager.rotatef(-90.0F, 0.0F, 0.0F, 1.0F);
                GlStateManager.scaled(1.5, 1.5, 1.5);
                font.drawString(">", -2.0F, -4.0F, color, false);
            } else if (style == STYLE_TRIANGLE) {
                RenderUtils.draw2DPolygon(0.0, 0.0, 5.0, 3, Utils.mergeAlpha(color, 255));
            }
        } finally {
            GlStateManager.popMatrix();
        }
        if (renderDistance) {
            double textRadius = radius - 13.0 * scale;
            GlStateManager.pushMatrix();
            try {
                GlStateManager.translated(this.x(textRadius), this.y(textRadius), 0.0);
                GlStateManager.scaled(0.8 * scale, 0.8 * scale, 0.8 * scale);
                String text = meters((int) mc.player.distanceTo(entity));
                font.drawString(text, -font.getStringWidth(text) / 2, -4.0F, -1, true);
            } finally {
                GlStateManager.popMatrix();
            }
        }

        return true;
    }

    public static boolean usesFont(int style) {
        return style == STYLE_GREATER_THAN;
    }

    public static String meters(int distance) {
        if (distance < 0 || distance >= METERS.length) return distance + "m";
        if (METERS[distance] == null) METERS[distance] = distance + "m";
        return METERS[distance];
    }

    /** Screen x of the point {@code radius} away from the crosshair, towards the last rendered entity. */
    public double x(double radius) {
        return this.geometry.x(radius);
    }

    /** Screen y of the point {@code radius} away from the crosshair, towards the last rendered entity. */
    public double y(double radius) {
        return this.geometry.y(radius, this.verticalScale);
    }

    /** Arrow direction on screen in degrees, for the last rendered entity. */
    public double rotation() {
        return this.geometry.rotation;
    }

    private static void drawChevron(int color, double scale) {
        if (color == -1) {
            GL11.glColor3d(1.0, 1.0, 1.0);
        } else {
            RenderUtils.glColor(color, 1.0F);
        }

        GL11.glEnable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glLineWidth((float) (3.0 * scale));
        GL11.glBegin(GL11.GL_LINE_STRIP);
        GL11.glVertex2d(-CHEVRON_X, CHEVRON_Y);
        GL11.glVertex2d(0.0, -5.0);
        GL11.glVertex2d(CHEVRON_X, CHEVRON_Y);
        GL11.glEnd();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
    }
}
