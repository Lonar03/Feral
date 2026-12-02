package pool.party.feral.module.impl.render;

import java.awt.Color;
import net.minecraft.client.render.Window;
import net.minecraft.entity.living.player.PlayerEntity;
import org.lwjgl.opengl.GL11;
import pool.party.feral.clickgui.HudPositionEditor;
import pool.party.feral.module.Module;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.HudPosition;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Utils;

public class Radar extends Module {
    private static final float BASE_SIZE = 100.0F;
    private static final float DEFAULT_POS_X = 5.0F;
    private static final float DEFAULT_POS_Y = 70.0F;
    private static final float CORNER_RADIUS = 8.0F;
    private static final int BACKGROUND_COLOR = new Color(0, 0, 0, 125).getRGB();
    private static final int OUTLINE_COLOR = Color.WHITE.getRGB();
    private final SliderSetting range;
    private final SliderSetting radarScale;
    private final ButtonSetting tracerLines;
    private final HudPosition position =
            new HudPosition((width, height) -> new float[] {DEFAULT_POS_X, DEFAULT_POS_Y}, new HudPosition.Size() {
                @Override
                public float width() {
                    return Radar.this.getRadarSize();
                }

                @Override
                public float height() {
                    return Radar.this.getRadarSize();
                }
            });

    public Radar() {
        super("Radar", Module.category.render);
        this.registerSetting(this.range = new SliderSetting("Range", " block", 20.0, 8.0, 256.0, 1.0));
        this.registerSetting(this.radarScale = new SliderSetting("Scale", 1.0, 0.5, 2.0, 0.1));
        this.registerSetting(this.tracerLines = new ButtonSetting("Show tracer lines", false));
        this.registerSetting(new ButtonSetting("Edit position", () -> mc.openScreen(new Radar.EditScreen())));
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END && Utils.nullCheck()) {
            if (mc.screen == null && !mc.options.debugEnabled) {
                this.renderRadar(false);
            }
        }
    }

    public float getPosX() {
        return this.position.getX();
    }

    public float getPosY() {
        return this.position.getY();
    }

    public float getRelativePosX() {
        return this.position.getRelativeX();
    }

    public float getRelativePosY() {
        return this.position.getRelativeY();
    }

    public void setRelativePosition(float normalizedX, float normalizedY) {
        this.position.setRelative(normalizedX, normalizedY);
    }

    public void setAbsolutePosition(float absoluteX, float absoluteY) {
        this.position.setAbsolute(absoluteX, absoluteY);
    }

    public void resetPosition() {
        this.position.reset();
    }

    private void renderRadar(boolean editing) {
        Window resolution = new Window(mc);
        this.position.sync(resolution);
        float x = this.position.getX();
        float y = this.position.getY();
        float size = this.getRadarSize();
        float centerX = x + size / 2.0F;
        float centerY = y + size / 2.0F;
        float visualScale = this.getRadarScale();
        RenderUtils.drawRoundedGradientOutlinedRectangle(
                x, y, x + size, y + size, 8.0F * visualScale, BACKGROUND_COLOR, OUTLINE_COLOR, OUTLINE_COLOR);
        RenderUtils.drawPolygon(centerX, centerY + 2.0F * visualScale, 5.0F * visualScale, 3, Color.WHITE.getRGB());
        double selectedRange = this.range.getInput();
        double selectedRangeSquared = selectedRange * selectedRange;
        double usableRadius = Math.max(1.0, size / 2.0F - 5.0F * visualScale);

        for (PlayerEntity player : mc.world.players) {
            if (player != mc.player && player.deathTicks == 0 && !AntiBot.isBot(player)) {
                double deltaX = player.x - mc.player.x;
                double deltaZ = player.z - mc.player.z;
                double horizontalDistanceSquared = deltaX * deltaX + deltaZ * deltaZ;
                if (!(horizontalDistanceSquared > selectedRangeSquared)) {
                    double playerAngle = mc.player.yaw + Math.toDegrees(Math.atan2(deltaX, deltaZ));
                    double radarDistance = Math.sqrt(horizontalDistanceSquared) / selectedRange * usableRadius;
                    double xOffset = radarDistance * Math.sin(Math.toRadians(playerAngle));
                    double yOffset = radarDistance * Math.cos(Math.toRadians(playerAngle));
                    double markerX = centerX - xOffset;
                    double markerY = centerY - yOffset;
                    if (this.tracerLines.isToggled()) {
                        this.drawTracer(centerX, centerY, markerX, markerY);
                    }

                    RenderUtils.drawPolygon(markerX, markerY, 3.0F * visualScale, 4, Color.RED.getRGB());
                }
            }
        }
    }

    private void drawTracer(double startX, double startY, double endX, double endY) {
        GL11.glPushMatrix();
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glLineWidth(0.5F);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glBegin(GL11.GL_LINES);
        GL11.glVertex2d(startX, startY);
        GL11.glVertex2d(endX, endY);
        GL11.glEnd();
        GL11.glPopAttrib();
        GL11.glPopMatrix();
    }

    private float getRadarScale() {
        return (float) this.radarScale.getInput();
    }

    private float getRadarSize() {
        return 100.0F * this.getRadarScale();
    }

    private class EditScreen extends HudPositionEditor {
        private EditScreen() {
            super("Drag the radar to reposition it.", 10);
        }

        @Override
        protected void syncAnchor(Window window) {
            Radar.this.position.sync(window);
        }

        @Override
        protected float anchorX() {
            return Radar.this.position.getX();
        }

        @Override
        protected float anchorY() {
            return Radar.this.position.getY();
        }

        @Override
        protected void drawPreview(float x, float y, Window window) {
            Radar.this.position.setAbsolute(x, y, window);
            Radar.this.renderRadar(true);
        }

        @Override
        protected boolean hitsPreview(int mouseX, int mouseY) {
            float size = Radar.this.getRadarSize();
            return mouseX >= Radar.this.position.getX()
                    && mouseX <= Radar.this.position.getX() + size
                    && mouseY >= Radar.this.position.getY()
                    && mouseY <= Radar.this.position.getY() + size;
        }

        @Override
        protected void resetAnchor() {
            Radar.this.resetPosition();
        }
    }
}
