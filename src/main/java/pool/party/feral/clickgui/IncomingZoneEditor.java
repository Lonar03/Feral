package pool.party.feral.clickgui;

import static pool.party.feral.module.impl.player.AntiFireball.ZoneSettings.max;
import static pool.party.feral.module.impl.player.AntiFireball.ZoneSettings.min;

import java.awt.Color;
import java.util.Arrays;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.options.GameOptions;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.DefaultVertexFormat;
import net.minecraft.client.render.vertex.Tesselator;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.Display;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import pool.party.feral.Feral;
import pool.party.feral.clickgui.animation.ScrollOffsetAnimation;
import pool.party.feral.helper.KeyInputTracker;
import pool.party.feral.helper.RotationHelper;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityRenderer;
import pool.party.feral.mixin.impl.accessor.IAccessorMouseHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.impl.client.Gui;
import pool.party.feral.module.impl.player.AntiFireball.ZoneSettings;
import pool.party.feral.module.impl.render.Freelook;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.platform.ornithe.ForgeEvents.EventPriority;
import pool.party.feral.platform.ornithe.ForgeEvents.RenderWorldLastEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.Phase;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.RenderTickEvent;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Theme;
import pool.party.feral.utility.font.FeralFontRenderer;
import pool.party.feral.utility.font.FontManager;
import pool.party.feral.utility.profile.Profile;
import pool.party.feral.utility.shader.ShaderUtils;

/** Edits a draft while the independent rear camera and world preview are active. */
public final class IncomingZoneEditor extends Screen {
    private static final String[] LABELS = {"Width", "Height", "Depth", "Left / right", "Up / down", "Forward / back"};
    private static final String[] ACTIONS = {"Save", "Reset", "Close"};
    private static final int ROW = 22, PADDING = 4, ACTION_HEIGHT = 16;

    private final Minecraft mc = Minecraft.getInstance();
    private final World world = this.mc.world;
    private final Profile profile = Feral.currentProfile;
    private final IAccessorEntityRenderer renderer = (IAccessorEntityRenderer) this.mc.gameRenderer;
    private final int previousView = this.mc.options.perspective;
    private final float previousDistance = this.renderer.getThirdPersonDistance();
    private final float previousOldDistance = this.renderer.getPreviousThirdPersonDistance();
    private final ZoneSettings settings;
    private final SliderSetting range;
    private final Preview preview = new Preview();
    private final ScrollOffsetAnimation zoom = new ScrollOffsetAnimation(160), wave = new ScrollOffsetAnimation(340);
    private final boolean catStyle;
    private final int panelWidth, panel, text, dim, accent, raised;
    private final double[] draft, saved, dragStart = new double[LABELS.length];
    private final double[] unitsX = new double[3], unitsY = new double[3];
    private final float[] rowHover = new float[LABELS.length];
    private final String[] hints = {"Drag a dot to resize", "", "", "Wheel: camera distance"};

    private Drag drag = Drag.NONE;
    private FeralFontRenderer header, font;
    private int scale, selected, resizeFace = -1, startX, startY, cursorX, cursorY, sneakCode, perspectiveCode;
    private boolean orbiting, registered;
    private float yaw, pitch, distance;
    private double inverseXX, inverseXY, inverseYY, waveX, waveY;
    private long lastFrame, savedAt;

    public IncomingZoneEditor(ZoneSettings settings, SliderSetting range, Module.category category) {
        this.settings = settings;
        this.range = range;
        this.draft = settings.values();
        this.saved = this.draft.clone();
        this.catStyle = !(this.mc.screen instanceof ClickGui) && (BigCatGui.INSTANCE.isOpen() || Gui.isBigCatStyle());
        this.panelWidth = this.catStyle ? 140 : 92;
        this.panel = this.catStyle ? 0xFF000000 | Gui.bigCatBackgroundColor.getRGB() : 0x6E000000;
        this.text = this.catStyle ? 0xFF000000 | Gui.bigCatTextColor.getRGB() : 0xFFDCDCDC;
        this.accent = this.catStyle ? CatColors.of(category) : 0xB8EF5350;
        this.dim = this.catStyle ? BigCatGui.mixColor(0xFF000000, this.text, 0.64F) : 0xB0A0A0A0;
        this.raised = this.catStyle ? BigCatGui.mixColor(this.panel, 0xFFFFFFFF, 0.1F) : 0x78000000;
        boolean detached = Freelook.isActive();
        this.yaw = detached ? Freelook.cameraYaw : this.mc.player.yaw;
        this.pitch = detached ? Freelook.cameraPitch : this.mc.player.pitch;
        this.distance = Float.isFinite(this.previousDistance) ? MathHelper.clamp(this.previousDistance, 1.25F, 16) : 4;
        this.zoom.reset(this.distance);
    }

    public static IncomingZoneEditor active() {
        Minecraft mc = Minecraft.getInstance();
        Screen screen = mc == null ? null : mc.screen;
        if (!(screen instanceof IncomingZoneEditor)) return null;
        IncomingZoneEditor editor = (IncomingZoneEditor) screen;
        return editor.registered && editor.valid() ? editor : null;
    }

    public float cameraYaw() {
        return this.yaw;
    }

    public float cameraPitch() {
        return this.pitch;
    }

    public float cameraDistance() {
        return this.distance;
    }

    /** Restore the exact entity captured at entry, even on a nested or interrupted render. */
    public static CameraAngles swapCameraAngles() {
        IncomingZoneEditor editor = active();
        if (editor == null || RotationHelper.get().swappedForMouseOver) return null;
        Entity camera = editor.mc.getCamera();
        if (camera == null) return null;
        float yaw = camera.yaw, lastYaw = camera.lastYaw, pitch = camera.pitch, lastPitch = camera.lastPitch;
        camera.yaw = camera.lastYaw = editor.yaw;
        camera.pitch = camera.lastPitch = editor.pitch;
        return () -> {
            camera.yaw = yaw;
            camera.lastYaw = lastYaw;
            camera.pitch = pitch;
            camera.lastPitch = lastPitch;
        };
    }

    @FunctionalInterface
    public interface CameraAngles extends AutoCloseable {
        @Override
        void close();
    }

    @Override
    public void init() {
        super.init();
        this.setOrbiting(false);
        this.scale = new Window(this.mc).getScale();
        this.header = this.catStyle ? catFont(1.05F) : Gui.getClickGuiHeaderFontRenderer();
        this.font = this.catStyle
                ? catFont(0.75F)
                : FontManager.getRendererForPixelHeight(
                        Gui.getSelectedFontName(),
                        MathHelper.clamp(6.5F * Gui.getSelectedFontSize(), 5, 7.5F),
                        0.5F * Gui.getSelectedFontThickness());
        this.lastFrame = System.currentTimeMillis();
        this.sneakCode = this.perspectiveCode = Integer.MIN_VALUE;
        this.updateBindings();
        if (this.registered) return;
        ForgeEvents.MinecraftForge.EVENT_BUS.register(this);
        this.registered = true;
        this.mc.options.perspective = 1;
    }

    @Override
    public boolean shouldPauseGame() {
        return false;
    }

    @Override
    public void tick() {
        if (!this.valid()) this.close();
        else if (!Display.isActive()) this.setOrbiting(false);
    }

    @Override
    public void removed() {
        this.setOrbiting(false);
        this.drag = Drag.NONE;
        this.wave.reset(0);
        if (!this.registered) return;
        ForgeEvents.MinecraftForge.EVENT_BUS.unregister(this);
        this.registered = false;
        this.renderer.setThirdPersonDistance(this.previousDistance);
        this.renderer.setPreviousThirdPersonDistance(this.previousOldDistance);
        this.mc.options.perspective = this.previousView;
    }

    private boolean valid() {
        return this.world == this.mc.world && this.mc.player != null && this.profile == Feral.currentProfile;
    }

    private void close() {
        if (this.mc.screen != this) return;
        this.mc.openScreen(null);
        if (this.world == this.mc.world && this.mc.player != null) this.mc.lockMouse();
    }

    @SubscribeEvent
    public void onFrame(RenderTickEvent event) {
        if (event.phase != Phase.START) return;
        if (active() != this) {
            this.setOrbiting(false);
            return;
        }
        this.mc.options.perspective = 1;
        this.updateBindings();
        boolean held = Display.isActive() && KeyInputTracker.isPhysicallyDown(this.perspectiveCode);
        if (held != this.orbiting) this.setOrbiting(held);
        else if (held) {
            this.mc.mouse.tick();
            IAccessorMouseHelper mouse = (IAccessorMouseHelper) this.mc.mouse;
            float s = this.mc.options.mouseSensitivity * 0.6F + 0.2F, speed = s * s * s * 8;
            this.yaw += mouse.getDeltaX() * speed * 0.15F;
            this.pitch = MathHelper.clamp(this.pitch + mouse.getDeltaY() * speed * 0.15F, -90, 90);
        }
        this.distance = this.zoom.getValue();
        this.renderer.setThirdPersonDistance(this.distance);
        this.renderer.setPreviousThirdPersonDistance(this.distance);
    }

    private void setOrbiting(boolean held) {
        if (this.orbiting == held) return;
        this.orbiting = held;
        this.drag = Drag.NONE;
        this.wave.setTarget(0);
        if (held) {
            this.cursorX = Mouse.getX();
            this.cursorY = Mouse.getY();
        }
        Mouse.setGrabbed(held);
        if (!held)
            Mouse.setCursorPosition(
                    MathHelper.clamp(this.cursorX, 0, this.mc.width - 1),
                    MathHelper.clamp(this.cursorY, 0, this.mc.height - 1));
        this.mc.mouse.tick();
    }

    private void updateBindings() {
        int sneak = this.mc.options.sneakKey.getKeyCode(), view = this.mc.options.togglePerspectiveKey.getKeyCode();
        if (sneak == this.sneakCode && view == this.perspectiveCode) return;
        this.sneakCode = sneak;
        this.perspectiveCode = view;
        this.hints[1] = "Hold " + GameOptions.getKeyName(sneak) + " to move";
        this.hints[2] = "Hold " + GameOptions.getKeyName(view) + ": orbit";
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void onWorldPreview(RenderWorldLastEvent event) {
        if (active() != this) return;
        this.fitRange();
        Vec3d center = RenderUtils.boxCenter(RenderUtils.interpolatedRenderBox(this.mc.player, event.partialTicks));
        Box box = ZoneSettings.bounds(center, this.draft);
        this.preview.project(box, this.scale, this.drag == Drag.RESIZE);
        int x = Mouse.getX() / this.scale, y = (this.mc.height - Mouse.getY() - 1) / this.scale;
        boolean hover = !this.orbiting && !this.overPanel(x, y);
        int handle = hover ? this.preview.pickHandle(x, y) : -1;
        if (hover && (handle >= 0 || this.preview.contains(x, y))) {
            this.waveX = x;
            this.waveY = y;
        } else {
            hover = false;
        }
        float target = hover || this.drag == Drag.RESIZE || this.drag == Drag.TRANSLATE ? 1 : 0;
        if (this.wave.getTarget() != target) this.wave.setTarget(target);
        int selected = this.drag == Drag.RESIZE ? this.resizeFace : handle;
        RenderUtils.withWorldOverlay(
                true,
                () -> this.preview.draw(
                        box, center, this.range.getInput(), selected, this.waveX, this.waveY, this.wave.getValue()));
    }

    @Override
    public void render(int mouseX, int mouseY, float partialTicks) {
        if (!this.valid()) return;
        this.updateBindings();
        this.fitRange();
        if (!this.orbiting) this.updateDrag(mouseX, mouseY);
        else mouseX = -1;
        long now = System.currentTimeMillis();
        float hoverStep = MathHelper.clamp((now - this.lastFrame) * 1.6F, 0, 120);
        this.lastFrame = now;
        fill(0, 0, this.width, this.height, 0x50000000);
        int left = this.left(), footer = this.footer();
        if (this.catStyle) {
            RenderUtils.drawRoundedRectangle(left - 2, 10, left + this.panelWidth + 2, footer + 20, 9, this.panel);
        } else {
            RenderUtils.drawRoundedGradientOutlinedRectangle(
                    left - 2, 10, left + this.panelWidth + 2, footer + 20, 10, this.panel, 0xFF516395, 0xFF614385);
        }
        centered(this.header, "Incoming zone", left, 14, this.panelWidth, this.text);
        if (!Arrays.equals(this.draft, this.saved))
            this.header.drawString("*", left + this.panelWidth - 9, 14, this.accent);
        this.drawControls(mouseX, mouseY, now, hoverStep);
    }

    private void drawControls(int mouseX, int mouseY, long now, float hoverStep) {
        int left = this.left() + PADDING, width = this.sliderWidth(), footer = this.footer();
        int fill = this.catStyle ? this.accent : Color.HSBtoRGB(now % 11000L / 11000F, 0.75F, 0.9F);
        this.font.drawString("DIMENSIONS", left, rowY(0) - 12, this.dim);
        this.font.drawString("POSITION", left, rowY(3) - 12, this.dim);
        for (int i = 0; i < this.draft.length; i++) {
            int top = rowY(i);
            float fade = this.rowHover[i] = MathHelper.clamp(
                    this.rowHover[i] + (this.overRow(i, mouseX, mouseY) ? hoverStep : -hoverStep), 0, 120);
            int shade = this.catStyle ? RenderUtils.withAlpha(-1, (int) (fade * 0.4F)) : (int) fade << 24;
            if (fade >= 1) rounded(left - PADDING, top, this.panelWidth, ROW - 2, this.catStyle ? 4 : 8, shade);
            float slider = width * (float) ((this.draft[i] - min(i)) / (max(i) - min(i)));
            float bar = top + ROW - 4, radius = this.catStyle ? 1.5F : 2;
            rounded(left, bar - radius, width, 2 * radius, 2 * radius, this.catStyle ? 0xFF070707 : 0xFF444647);
            float r = Math.min(radius, slider / 2);
            if (r > 0) rounded(left, bar - r, slider, 2 * r, 2 * r, fill);
            if (this.catStyle) rounded(left + slider - 3, bar - 3, 6, 6, 3, this.text);
            int color = i != this.selected
                    ? this.text
                    : this.catStyle
                            ? this.accent
                            : Theme.getGradient(Theme.DESCRIPTOR[0], Theme.DESCRIPTOR[1], i * 0.5);
            String value = this.font.fit(Double.toString(this.draft[i]), width * 0.42F);
            int valueWidth = this.font.getStringWidth(value);
            this.font.drawString(this.font.fit(LABELS[i], width - valueWidth - 4), left, top + 3, color);
            this.font.drawString(value, left + width - valueWidth, top + 3, this.catStyle ? this.accent : 0xFF55FFFF);
        }
        int stride = width / ACTIONS.length, action = this.actionAt(mouseX, mouseY);
        float actionY = footer + (ACTION_HEIGHT - this.font.getFontHeight()) / 2F;
        for (int i = 0; i < ACTIONS.length; i++) {
            int x = left + i * stride;
            boolean hover = i == action;
            if (this.catStyle || hover)
                rounded(
                        x,
                        footer,
                        stride - 1,
                        ACTION_HEIGHT,
                        this.catStyle ? 8 : 4,
                        this.catStyle && hover ? this.accent : this.raised);
            String label = this.font.fit((this.catStyle ? "" : "[=]  ") + ACTIONS[i], stride - 2);
            centered(this.font, label, x, actionY, stride, this.catStyle && hover ? 0xFF000000 : this.text);
        }
        int y = 16;
        for (String line : this.hints) {
            this.font.drawString(this.font.fit(line, this.left() - 24), 12, y, y == 16 ? this.text : this.dim);
            y += y == 16 ? 15 : 13;
        }

        long elapsed = now - this.savedAt;
        if (this.savedAt != 0 && elapsed < 1700) {
            int alpha = (int) (230 * Math.min(1, elapsed / 120.0) * Math.min(1, (1700 - elapsed) / 300.0));
            if (alpha >= 8) {
                int w = MathHelper.clamp(this.left() - 24, 84, 114);
                int x = Math.max(8, (this.left() - w) / 2), top = this.height - 32;
                rounded(x, top, w, 22, 8, RenderUtils.withAlpha(this.panel, alpha));
                centered(
                        this.font,
                        "Zone saved",
                        x,
                        top + 7,
                        w,
                        RenderUtils.withAlpha(this.catStyle ? this.accent : 0xA1E8C1, alpha));
            }
        }
    }

    private static FeralFontRenderer catFont(float scale) {
        return FontManager.getHudRenderer(
                Gui.getSelectedFontName(), scale * Gui.getSelectedFontSize(), Gui.getSelectedFontThickness());
    }

    private static void centered(FeralFontRenderer font, String text, float x, float y, float width, int color) {
        font.drawString(text, x + (width - font.getStringWidth(text)) / 2F, y, color);
    }

    private static void rounded(float x, float y, float w, float h, float radius, int color) {
        RenderUtils.drawRoundedRectangle(x, y, x + w, y + h, radius, color);
    }

    private int left() {
        return this.width - this.panelWidth - 16;
    }

    private static int rowY(int row) {
        return 38 + row * ROW + (row >= 3 ? 16 : 0);
    }

    private int footer() {
        return rowY(this.draft.length - 1) + ROW + 8;
    }

    private int sliderWidth() {
        return this.panelWidth - 2 * PADDING;
    }

    private int actionAt(int x, int y) {
        int left = this.left() + PADDING, stride = this.sliderWidth() / ACTIONS.length;
        return inside(x, y, left, this.footer(), stride * ACTIONS.length, ACTION_HEIGHT)
                        && (x - left) % stride < stride - 1
                ? (x - left) / stride
                : -1;
    }

    private boolean overPanel(int x, int y) {
        return inside(x, y, this.left() - 2, 10, this.panelWidth + 4, this.footer() + ACTION_HEIGHT - 6);
    }

    private boolean overRow(int row, int x, int y) {
        return inside(x, y, this.left() + PADDING, rowY(row), this.sliderWidth(), ROW);
    }

    private static boolean inside(int x, int y, int left, int top, int width, int height) {
        return x >= left && x < left + width && y >= top && y < top + height;
    }

    private void fitRange() {
        double radius = this.range.getInput(), far = 0;
        for (int i = 0; i < 3; i++) {
            double extent = Math.abs(this.draft[i + 3]) + this.draft[i] / 2;
            far += extent * extent;
        }
        far = Math.sqrt(far);
        if (far <= radius + 1.0E-9) return;
        double floor = Math.sqrt(3) * 0.25, factor = (radius - floor) / (far - floor);
        for (int i = 0; i < 3; i++) {
            this.draft[i] = 0.5 + (this.draft[i] - 0.5) * factor;
            this.draft[i + 3] *= factor;
        }
    }

    private void setDraft(int axis, double value) {
        double rounded = Math.round(10 * MathHelper.clamp(value, min(axis), max(axis))) / 10.0;
        if (this.draft[axis] == rounded) return;
        this.draft[axis] = rounded;
        this.fitRange();
    }

    private void save() {
        if (!this.valid()) return;
        this.fitRange();
        this.settings.save(this.draft);
        System.arraycopy(this.draft, 0, this.saved, 0, this.draft.length);
        this.savedAt = System.currentTimeMillis();
        if (this.profile != null) this.profile.getModule().saved = false;
    }

    @Override
    protected void keyPressed(char character, int key) {
        this.updateBindings();
        if (key == Keyboard.KEY_ESCAPE) {
            this.close();
            return;
        }
        if (key == this.perspectiveCode || key == this.sneakCode || this.orbiting) return;
        boolean sneak = KeyInputTracker.isPhysicallyDown(this.sneakCode);
        if (key == Keyboard.KEY_RETURN || key == Keyboard.KEY_NUMPADENTER) this.save();
        else if (key == Keyboard.KEY_TAB) this.selected = (this.selected + (sneak ? 5 : 1)) % LABELS.length;
        else if (key == Keyboard.KEY_LEFT || key == Keyboard.KEY_RIGHT)
            this.setDraft(
                    this.selected,
                    this.draft[this.selected] + (key == Keyboard.KEY_LEFT ? -1 : 1) * (sneak ? 0.5 : 0.1));
    }

    @Override
    public void handleMouse() {
        super.handleMouse();
        int wheel = Mouse.getEventDWheel();
        if (wheel != 0) this.zoom.setTarget(MathHelper.clamp(this.zoom.getTarget() - wheel / 240.0F, 1.25F, 16));
    }

    @Override
    protected void mouseClicked(int x, int y, int button) {
        this.updateBindings();
        if (button != 0 || this.orbiting || KeyInputTracker.isPhysicallyDown(this.perspectiveCode)) return;
        int action = this.actionAt(x, y);
        if (action >= 0) {
            if (action == 0) this.save();
            else if (action == 1) {
                double[] defaults = ZoneSettings.defaults();
                for (int i = 0; i < defaults.length; i++) this.setDraft(i, defaults[i]);
            } else this.close();
            return;
        }
        for (int i = 0; i < this.draft.length; i++) {
            if (!this.overRow(i, x, y)) continue;
            this.selected = i;
            this.drag = Drag.SLIDER;
            this.updateDrag(x, y);
            return;
        }
        double[] center = this.preview.center();
        if (this.overPanel(x, y) || center == null) return;
        int handle = this.preview.pickHandle(x, y);
        boolean translate = KeyInputTracker.isPhysicallyDown(this.sneakCode);
        if (handle >= 0 || translate && this.preview.contains(x, y))
            this.startWorldDrag(x, y, handle, center, translate);
    }

    private void startWorldDrag(int x, int y, int handle, double[] center, boolean translate) {
        System.arraycopy(this.draft, 0, this.dragStart, 0, this.draft.length);
        this.startX = x;
        this.startY = y;
        this.resizeFace = handle;
        for (int axis = 0; axis < 3; axis++) {
            double[] point = this.preview.faceCenter(axis * 2 + 1);
            double factor = 2 / this.draft[axis];
            if (point == null) {
                point = this.preview.faceCenter(axis * 2);
                factor = -factor;
            }
            this.unitsX[axis] = point == null ? 0 : (point[0] - center[0]) * factor;
            this.unitsY[axis] = point == null ? 0 : (point[1] - center[1]) * factor;
        }
        if (!translate) {
            int axis = handle / 2;
            if (Math.hypot(this.unitsX[axis], this.unitsY[axis]) >= 2) this.drag = Drag.RESIZE;
            return;
        }
        // Jᵀ(JJᵀ)⁻¹ keeps translation in the plane of the screen with minimum world displacement.
        double xx = dot(this.unitsX, this.unitsX),
                xy = dot(this.unitsX, this.unitsY),
                yy = dot(this.unitsY, this.unitsY);
        double det = xx * yy - xy * xy;
        if (det < 1.0E-6) return;
        this.inverseXX = yy / det;
        this.inverseXY = -xy / det;
        this.inverseYY = xx / det;
        this.drag = Drag.TRANSLATE;
    }

    private void updateDrag(int x, int y) {
        double dx = x - this.startX, dy = y - this.startY;
        if (this.drag == Drag.SLIDER) {
            int i = this.selected;
            this.setDraft(i, min(i) + (max(i) - min(i)) * (x - this.left() - PADDING) / this.sliderWidth());
        } else if (this.drag == Drag.RESIZE) {
            int axis = this.resizeFace / 2;
            double ux = this.unitsX[axis], uy = this.unitsY[axis];
            double delta = (dx * ux + dy * uy) / (ux * ux + uy * uy);
            this.setDraft(axis, this.dragStart[axis] + delta * ((this.resizeFace & 1) == 0 ? -2 : 2));
        } else if (this.drag == Drag.TRANSLATE) {
            double u = dx * this.inverseXX + dy * this.inverseXY, v = dx * this.inverseXY + dy * this.inverseYY;
            for (int i = 0; i < 3; i++)
                this.setDraft(i + 3, this.dragStart[i + 3] + this.unitsX[i] * u + this.unitsY[i] * v);
        }
    }

    @Override
    protected void mouseReleased(int x, int y, int button) {
        if (button == 0) this.drag = Drag.NONE;
    }

    private static double dot(double[] a, double[] b) {
        return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
    }

    private enum Drag {
        NONE,
        SLIDER,
        RESIZE,
        TRANSLATE
    }

    /** Projects the handles and draws the depth-tested world preview. */
    private static final class Preview {
        private static final int[][] FACES = {
            {0, 4, 6, 2}, {1, 3, 7, 5}, {0, 1, 5, 4}, {2, 6, 7, 3}, {0, 2, 3, 1}, {4, 5, 7, 6}
        };
        private static final Direction[] DIRECTIONS = {
            Direction.WEST, Direction.EAST, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH
        };
        private static final float[][] STRIPS = sphereStrips();
        private static ShaderUtils effects;
        private static boolean triedEffects;

        private final double[][] corners = new double[8][3], points = new double[15][3];
        private final boolean[] projected = new boolean[15];
        private final int[] handles = {-1, -1, -1};
        private final double[] camera = new double[3];
        private RenderUtils.ProjectionContext projection;
        private int scale = 1, mask;
        private double radius = 22;

        void project(Box zone, int scale, boolean lockHandles) {
            this.scale = scale;
            this.projection = RenderUtils.captureProjectionContext(this.projection, scale);
            RenderUtils.cameraPosition(this.projection, this.camera);
            double[] lo = {zone.minX, zone.minY, zone.minZ}, hi = {zone.maxX, zone.maxY, zone.maxZ};
            double[] mid = {(lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2, (lo[2] + hi[2]) / 2};
            this.mask = 0;
            for (int axis = 0; axis < 3; axis++) {
                if (this.camera[axis] < lo[axis]) this.mask |= 1 << (axis * 2);
                if (this.camera[axis] > hi[axis]) this.mask |= 2 << (axis * 2);
            }
            if (this.mask == 0) this.mask = 63;
            double minX = Double.POSITIVE_INFINITY, minY = minX, maxX = -minX, maxY = maxX;
            for (int i = 0; i < this.corners.length; i++) {
                double[] corner = this.corners[i];
                for (int axis = 0; axis < 3; axis++) corner[axis] = (i & (1 << axis)) == 0 ? lo[axis] : hi[axis];
                this.project(i, corner[0], corner[1], corner[2]);
                if (!this.projected[i]) continue;
                minX = Math.min(minX, this.points[i][0]);
                minY = Math.min(minY, this.points[i][1]);
                maxX = Math.max(maxX, this.points[i][0]);
                maxY = Math.max(maxY, this.points[i][1]);
            }
            this.radius =
                    Double.isFinite(minX) ? MathHelper.clamp(Math.hypot(maxX - minX, maxY - minY) * .28, 22, 72) : 22;
            for (int face = 0; face < FACES.length; face++) {
                int axis = face / 2;
                double edge = (face & 1) == 0 ? lo[axis] : hi[axis];
                this.project(face + 8, axis == 0 ? edge : mid[0], axis == 1 ? edge : mid[1], axis == 2 ? edge : mid[2]);
            }
            this.project(14, mid[0], mid[1], mid[2]);
            if (lockHandles) return;
            for (int axis = 0; axis < 3; axis++) {
                int low = axis * 2, high = low + 1;
                double[] a = this.faceCenter(low), b = this.faceCenter(high);
                this.handles[axis] = a != null && (b == null || a[2] <= b[2]) ? low : b != null ? high : -1;
            }
        }

        private void project(int i, double x, double y, double z) {
            double[] p = this.points[i];
            this.projected[i] = RenderUtils.projectTo2D(this.projection, x, y, z, p)
                    && Double.isFinite(p[0])
                    && Double.isFinite(p[1])
                    && p[2] >= 0
                    && p[2] <= 1;
        }

        double[] center() {
            return this.projected[14] ? this.points[14] : null;
        }

        double[] faceCenter(int face) {
            return face >= 0 && this.projected[face + 8] ? this.points[face + 8] : null;
        }

        int pickHandle(int x, int y) {
            int result = -1;
            double best = 100;
            for (int face : this.handles) {
                double[] p = this.faceCenter(face);
                if (p == null) continue;
                double dx = p[0] - x, dy = p[1] - y, distance = dx * dx + dy * dy;
                if (distance <= best) {
                    best = distance;
                    result = face;
                }
            }
            return result;
        }

        boolean contains(int x, int y) {
            for (int face = 0; face < FACES.length; face++) {
                int[] f = FACES[face];
                if ((this.mask & (1 << face)) != 0
                        && this.projected[f[0]]
                        && this.projected[f[1]]
                        && this.projected[f[2]]
                        && this.projected[f[3]]
                        && (insideTriangle(x, y, this.points[f[0]], this.points[f[1]], this.points[f[2]])
                                || insideTriangle(x, y, this.points[f[0]], this.points[f[2]], this.points[f[3]])))
                    return true;
            }
            return false;
        }

        private static boolean insideTriangle(double x, double y, double[] a, double[] b, double[] c) {
            double ax = a[0] - c[0], ay = a[1] - c[1], bx = b[0] - c[0], by = b[1] - c[1];
            double px = x - c[0], py = y - c[1], det = ax * by - ay * bx;
            if (Math.abs(det) < 1e-6) return false;
            double u = (px * by - py * bx) / det, v = (ax * py - ay * px) / det;
            return u >= -1e-6 && v >= -1e-6 && u + v <= 1.000001;
        }

        void draw(Box zone, Vec3d origin, double range, int selected, double waveX, double waveY, float wave) {
            for (int pass = 1; pass <= 2; pass++) {
                GL11.glDepthFunc(pass == 1 ? GL11.GL_GREATER : GL11.GL_LEQUAL);
                sphere(origin, range, .0325F * pass);
                int color = RenderUtils.withAlpha(0xEF5350, (int) (255 * .125F * pass));
                for (int face = 0; face < DIRECTIONS.length; face++) {
                    if ((this.mask & (1 << face)) != 0)
                        RenderUtils.drawBoxFace(zone, DIRECTIONS[face], color, 0, true, false);
                }
            }
            this.effects(waveX, waveY, wave);
            this.dots(selected);
        }

        private static void sphere(Vec3d origin, double range, float alpha) {
            GL11.glLineWidth(3);
            GL11.glColor4f(1, 1, 1, alpha);
            for (float[] strip : STRIPS) {
                GL11.glBegin(GL11.GL_LINE_STRIP);
                for (int i = 0; i < strip.length; i += 3) {
                    GL11.glVertex3d(
                            origin.x + strip[i] * range,
                            origin.y + strip[i + 1] * range,
                            origin.z + strip[i + 2] * range);
                }
                GL11.glEnd();
            }
        }

        private static float[][] sphereStrips() {
            float[][] strips = new float[21][49 * 3];
            for (int strip = 0; strip < strips.length; strip++) {
                for (int i = 0; i <= 48; i++) {
                    double lat = strip < 9 ? (strip - 4) * Math.PI / 10 : -Math.PI / 2 + Math.PI * i / 48;
                    double lon = strip < 9 ? i * Math.PI / 24 : (strip - 9) * Math.PI / 6;
                    double horizontal = Math.cos(lat);
                    strips[strip][i * 3] = (float) (Math.cos(lon) * horizontal);
                    strips[strip][i * 3 + 1] = (float) Math.sin(lat);
                    strips[strip][i * 3 + 2] = (float) (Math.sin(lon) * horizontal);
                }
            }
            return strips;
        }

        private void effects(double x, double y, float wave) {
            if (!triedEffects) {
                triedEffects = true;
                try {
                    effects = new ShaderUtils("feral:shaders/incoming_zone.fsh");
                } catch (RuntimeException unavailable) {
                    LogManager.getLogger().warn("Incoming zone glow unavailable; using the plain preview", unavailable);
                }
            }
            if (effects == null) return;
            int old = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            effects.init();
            try {
                for (int i = 0; i < this.handles.length; i++) {
                    double[] p = this.faceCenter(this.handles[i]);
                    effects.setUniformf(
                            "dots[" + i + "]", p == null ? -10000 : (float) p[0], p == null ? -10000 : (float) p[1]);
                }
                effects.setUniformf("wave", (float) x, (float) y, (float) (6 + this.radius * wave), wave);
                effects.setUniformf("viewport", this.scale, Display.getHeight());
                Tesselator tess = Tesselator.getInstance();
                BufferBuilder vertices = tess.getBuffer();
                // Feed normalized face coordinates to Feral's shared vertex shader.
                vertices.begin(GL11.GL_QUADS, DefaultVertexFormat.POSITION_TEX);
                for (int face = 0; face < FACES.length; face++) {
                    if ((this.mask & (1 << face)) == 0) continue;
                    for (int i = 0; i < 4; i++) {
                        double[] p = this.corners[FACES[face][i]];
                        vertices.vertex(p[0], p[1], p[2])
                                .texture(i / 2, i == 1 || i == 2 ? 1 : 0)
                                .nextVertex();
                    }
                }
                tess.end();
            } finally {
                GL20.glUseProgram(old);
            }
        }

        private void dots(int selected) {
            int matrix = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            GL11.glLoadIdentity();
            GL11.glOrtho(
                    0, (double) Display.getWidth() / this.scale, (double) Display.getHeight() / this.scale, 0, 0, 1);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();
            GL11.glLoadIdentity();
            try {
                for (int face : this.handles) {
                    double[] p = this.faceCenter(face);
                    if (p == null) continue;
                    float r = face == selected ? 3.5F : 2.75F;
                    GL11.glPushMatrix();
                    try {
                        GL11.glTranslated(0, 0, -p[2] + 1e-7);
                        rounded((float) p[0] - r, (float) p[1] - r, 2 * r, 2 * r, r, 0xE6FFB6AE);
                    } finally {
                        GL11.glPopMatrix();
                    }
                }
            } finally {
                GL11.glPopMatrix();
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
                GL11.glMatrixMode(matrix);
            }
        }
    }
}
