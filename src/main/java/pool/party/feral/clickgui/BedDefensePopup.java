package pool.party.feral.clickgui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.platform.GlStateManager;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import pool.party.feral.module.impl.player.BedDefense;
import pool.party.feral.module.impl.player.BedDefense.Placement;
import pool.party.feral.module.impl.player.BedDefense.Preset;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.font.FeralFontRenderer;

/** Shared modal drawn by the owning Click GUI; the GUI screen never changes except to start recording. */
public final class BedDefensePopup {
    private static BedDefensePopup active;
    private static final int WIDTH = 340, HEIGHT = 224, BUTTON_HEIGHT = 18;
    private static final int LIST_X = 10, LIST_Y = 50, LIST_WIDTH = 128, ROW = 24, VIEW_ROWS = 6;
    private static final int PREVIEW_X = 146, PREVIEW_WIDTH = WIDTH - 156, PREVIEW_HEIGHT = 113;
    private static final int ACTION_Y = 198;
    private static final float ACTION_WIDTH = (PREVIEW_WIDTH - 12) / 3F, ACTION_STRIDE = ACTION_WIDTH + 6;
    private static final int NAME_X = 75, NAME_Y = 65, NAME_ACTION_Y = NAME_Y + 67;

    private enum Control {
        CLOSE("Close", 278, 9, 51, popup -> close(popup.owner)),
        RECORD("+ Record layout", LIST_X, ACTION_Y, LIST_WIDTH, BedDefensePopup::toggleRecording),
        RENAME("Rename", PREVIEW_X, ACTION_Y, ACTION_WIDTH, BedDefensePopup::openRename),
        DUPLICATE("Duplicate", PREVIEW_X + ACTION_STRIDE, ACTION_Y, ACTION_WIDTH, BedDefensePopup::duplicate),
        DELETE("Delete", PREVIEW_X + 2 * ACTION_STRIDE, ACTION_Y, ACTION_WIDTH, BedDefensePopup::delete),
        CANCEL("Cancel", NAME_X + 11, NAME_ACTION_Y, 78, BedDefensePopup::cancelName),
        CONFIRM("Start", NAME_X + 100, NAME_ACTION_Y, 79, BedDefensePopup::confirmName);
        static final Control[] MAIN = {CLOSE, RECORD, RENAME, DUPLICATE, DELETE}, PROMPT = {CANCEL, CONFIRM};
        final String label;
        final float x, y, width;
        final Consumer<BedDefensePopup> action;

        Control(String label, float x, float y, float width, Consumer<BedDefensePopup> action) {
            this.label = label;
            this.x = x;
            this.y = y;
            this.width = width;
            this.action = action;
        }

        boolean needsCustom() {
            return this == RENAME || this == DUPLICATE || this == DELETE;
        }
    }

    private final BedDefense defense;
    private final Screen owner;
    private final Minecraft mc = Minecraft.getInstance();
    private final TextFieldWidget input = new TextFieldWidget(0, mc.textRenderer, 0, 0, 168, 18);
    private final BedDefensePreview preview = new BedDefensePreview();
    private final BigCatGui.KeyedAnim toggles = new BigCatGui.KeyedAnim(), selection = new BigCatGui.KeyedAnim();
    private long lastFrame = System.nanoTime();
    private int frame;
    private Preset selected, dragged, deletePending;
    private int scroll;
    private float scale = 1, x, y;
    private float dragY;
    private String materials = "", dimensions = "", error = "";
    private Control nameAction;
    private FeralFontRenderer font, title;
    private boolean cat;
    private int panel, field, raised, text, dim, accent;

    private BedDefensePopup(BedDefense defense, Screen owner) {
        this.defense = defense;
        this.owner = owner;
        this.input.setMaxLength(32);
        this.input.setHasBorder(false);
        this.select(defense.orderedPresets().stream().findFirst().orElse(null));
    }

    public static void open(BedDefense defense) {
        Screen owner = Minecraft.getInstance().screen;
        if (owner instanceof ClickGui || BigCatGui.INSTANCE.ownsScreen(owner)) {
            active = new BedDefensePopup(defense, owner);
        }
    }

    static BedDefensePopup forScreen(Screen screen) {
        return active != null && active.owner == screen ? active : null;
    }

    static void close(Screen screen) {
        if (forScreen(screen) != null) active = null;
    }

    static boolean handleMouse(Screen screen) {
        BedDefensePopup popup = forScreen(screen);
        if (popup == null) return false;
        popup.mouseAt(
                Mouse.getEventButton(),
                Mouse.getEventButtonState(),
                Mouse.getEventDWheel(),
                popup.mouseX(),
                popup.mouseY());
        return true;
    }

    static boolean handleKey(Screen screen, char ch, int code) {
        BedDefensePopup popup = forScreen(screen);
        if (popup == null) return false;
        popup.key(ch, code);
        return true;
    }

    private void select(Preset preset) {
        if (preset == this.selected) return;
        this.selected = preset;
        this.deletePending = null;
        this.preview.select(preset);
        this.dimensions = preset == null ? "" : this.preview.dimensions();
        Map<String, Integer> counts = new LinkedHashMap<>();
        if (preset != null) {
            for (Placement p : preset.placements) counts.merge(p.materialName(), 1, Integer::sum);
        }
        StringJoiner result = new StringJoiner("  /  ");
        counts.forEach((material, count) -> result.add(count + " " + material));
        this.materials = result.toString();
    }

    void render(
            boolean cat,
            float preferredScale,
            int base,
            int foreground,
            int highlight,
            FeralFontRenderer font,
            FeralFontRenderer title) {
        Window screen = new Window(this.mc);
        float sw = (float) screen.getScaledWidth();
        float sh = (float) screen.getScaledHeight();
        this.scale = Math.max(0.1F, Math.min(preferredScale, Math.min((sw - 10) / WIDTH, (sh - 10) / HEIGHT)));
        this.x = (sw / this.scale - WIDTH) / 2;
        this.y = (sh / this.scale - HEIGHT) / 2;
        this.font = font;
        this.title = title;
        this.cat = cat;
        this.panel = cat ? opaque(base) : 0xF00A0A0D;
        this.field = cat ? this.panel : 0xFF15151B;
        this.raised = cat ? boost(this.panel, 24) : 0xFF24242D;
        this.text = cat ? opaque(foreground) : 0xFFDDDDDD;
        this.dim = cat ? BigCatGui.mixColor(0xFF000000, this.text, .64F) : 0xFFAAAAAF;
        this.accent = opaque(highlight);
        long now = System.nanoTime();
        float dt = Math.min(.1F, (now - this.lastFrame) / 1.0E9F);
        this.lastFrame = now;
        this.toggles.begin(++this.frame, dt);
        this.selection.begin(this.frame, dt);

        List<Preset> order = this.defense.orderedPresets();
        if (!order.contains(this.selected)) this.select(order.isEmpty() ? null : order.get(0));
        this.limitScroll(order.size());
        float mx = this.mouseX(), my = this.mouseY();
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        int textureUnit = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager.activeTexture(GL13.GL_TEXTURE0);
        GlStateManager.disableTexture();
        GlStateManager.enableTexture();
        GlStateManager.pushMatrix();
        try {
            GlStateManager.disableDepthTest();
            GlStateManager.scaled(this.scale, this.scale, 1);
            rect(0, 0, sw / this.scale, sh / this.scale, 0x66000000);
            this.card(this.x, this.y, WIDTH, HEIGHT);
            if (!this.cat) rect(this.x + 8, this.y + 29, this.x + WIDTH - 8, this.y + 30, 0x66516395);
            this.label("Bed Defense", this.x + 11, this.y + 8, 220, this.text, this.title);
            this.label("Preset priority", this.x + 11, this.y + 36, 130, this.dim, this.font);
            boolean naming = this.nameAction != null;
            float underX = naming ? -10000 : mx, underY = naming ? -10000 : my;
            for (int i = this.scroll; i < Math.min(order.size(), this.scroll + VIEW_ROWS); i++) {
                Preset preset = order.get(i);
                float row = this.rowY(i);
                float rx = this.x + LIST_X;
                float pick = this.selection.towards(preset, preset == this.selected, 3.2F, true);
                boolean hovered = over(underX, underY, rx, row, LIST_WIDTH, ROW - 2);
                int bg = BigCatGui.mixColor(
                        this.cat ? boost(this.panel, hovered ? 15 : 9) : hovered ? this.raised : this.field,
                        this.cat ? BigCatGui.mixColor(boost(this.panel, 9), this.accent, .16F) : 0xFF30303D,
                        pick);
                if (this.cat) {
                    round(rx, row, LIST_WIDTH, ROW - 2, 5, bg);
                } else {
                    rect(rx, row, rx + LIST_WIDTH, row + ROW - 2, bg);
                    if (pick > .01F) rect(rx, row, rx + 2, row + ROW - 2, 0xFF614385);
                }
                this.label((i + 1) + ". " + preset.name, rx + 6, row + 3, 92, this.text, this.font);
                this.label(preset.custom ? "Custom" : "Built-in", rx + 6, row + 13, 92, this.dim, this.font, 8);
                if (this.cat) {
                    BigCatGui.paintSwitch(
                            RenderUtils::drawRoundedRectangle,
                            rx + 101,
                            row + 6,
                            22,
                            11,
                            1.5F,
                            this.toggles.towards(preset, preset.isEnabled(), 3F, true),
                            this.accent,
                            this.text,
                            255);
                } else {
                    this.label(
                            preset.isEnabled() ? "[+]" : "[-]",
                            rx + 103,
                            row + 7,
                            23,
                            preset.isEnabled() ? 0xFF14FF00 : this.text,
                            this.font);
                }
            }
            if (this.isReordering(my, order)) {
                int row = this.dropIndex(my, order.size());
                if (row >= this.scroll && row < this.scroll + VIEW_ROWS) {
                    round(this.x + LIST_X, this.rowY(row), LIST_WIDTH, 2, 1, this.accent);
                }
            }
            if (this.selected != null) {
                float previewX = this.x + PREVIEW_X, previewY = this.y + LIST_Y;
                this.label(this.selected.name, previewX, this.y + 35, PREVIEW_WIDTH, this.text, this.font);
                this.previewFrame(previewX, previewY, PREVIEW_WIDTH, PREVIEW_HEIGHT);
                this.preview.draw(
                        mx,
                        previewX + 2,
                        previewY + 2,
                        PREVIEW_WIDTH - 4,
                        PREVIEW_HEIGHT - 4,
                        this.scale * screen.getScale());
                this.label(this.dimensions, previewX, this.y + 167, PREVIEW_WIDTH - 64, this.dim, this.font, 8);
                this.label("Drag to rotate", previewX + PREVIEW_WIDTH - 61, this.y + 167, 61, this.dim, this.font, 8);
                this.hint(this.materials, previewX, this.y + 180, PREVIEW_WIDTH);
            }
            this.drawControls(underX, underY, false);
            if (naming) {
                rect(this.x, this.y, this.x + WIDTH, this.y + HEIGHT, 0xB9000000);
                float fx = this.x + NAME_X, fy = this.y + NAME_Y;
                boolean renaming = this.nameAction == Control.RENAME;
                this.card(fx, fy, 190, 94);
                this.label(renaming ? "Rename layout" : "Record a layout", fx + 10, fy + 8, 170, this.text, this.title);
                this.hint(
                        renaming ? "Choose a unique layout name." : "Build around a bed, then Ctrl+R",
                        fx + 10,
                        fy + 25,
                        170);
                this.previewFrame(fx + 10, fy + 40, 170, 18);
                this.input.x = Math.round(fx + 11);
                this.input.y = Math.round(fy + 41);
                GlStateManager.pushMatrix();
                try {
                    GlStateManager.translatef(0, 4, 0);
                    this.input.render();
                } finally {
                    GlStateManager.popMatrix();
                }
                this.drawControls(mx, my, true);
            }
        } finally {
            GlStateManager.popMatrix();
            if (textureUnit >= GL13.GL_TEXTURE0) GlStateManager.activeTexture(textureUnit);
            if (depth) GlStateManager.enableDepthTest();
        }
    }

    private void mouseAt(int button, boolean pressed, int wheel, float mx, float my) {
        if (this.frame == 0) {
            if (button == 0 && pressed) close(this.owner);
            return;
        }
        if (this.nameAction != null) {
            if (button == 0 && pressed) {
                Control control = this.controlAt(mx, my, true);
                if (control == null) this.input.mouseClicked((int) mx, (int) my, button);
                else control.action.accept(this);
            }
            return;
        }
        List<Preset> order = this.defense.orderedPresets();
        boolean inList = over(mx, my, this.x + LIST_X, this.y + LIST_Y, LIST_WIDTH, VIEW_ROWS * ROW);
        if (wheel != 0 && inList) {
            this.scroll -= Integer.signum(wheel);
            this.limitScroll(order.size());
        }
        if (button != 0) return;
        if (!pressed) {
            if (this.isReordering(my, order)) {
                this.defense.movePreset(this.dragged, this.dropIndex(my, order.size()));
            }
            this.dragged = null;
            this.preview.endDrag(mx);
            return;
        }
        this.error = "";
        Control control = this.controlAt(mx, my, false);
        if (control != Control.DELETE) this.deletePending = null;
        if (!over(mx, my, this.x, this.y, WIDTH, HEIGHT)) {
            close(this.owner);
        } else if (control != null) {
            control.action.accept(this);
        } else if (inList) {
            int index = this.scroll + (int) ((my - this.y - LIST_Y) / ROW);
            if (index < order.size()) {
                Preset preset = order.get(index);
                if (my >= this.rowY(index) + ROW - 2) return;
                if (mx >= this.x + LIST_X + 101) {
                    this.defense.togglePreset(preset);
                } else {
                    if (preset == this.selected) this.preview.restart();
                    else this.select(preset);
                    this.dragged = preset;
                    this.dragY = my;
                }
            }
        } else if (this.selected != null
                && over(mx, my, this.x + PREVIEW_X, this.y + LIST_Y, PREVIEW_WIDTH, PREVIEW_HEIGHT)) {
            this.preview.beginDrag(mx);
        }
    }

    private void drawControls(float mx, float my, boolean naming) {
        for (Control control : naming ? Control.PROMPT : Control.MAIN) {
            if (!control.needsCustom() || this.selected != null) this.drawButton(control, mx, my);
        }
    }

    private Control controlAt(float mx, float my, boolean naming) {
        for (Control control : naming ? Control.PROMPT : Control.MAIN) {
            if (this.enabled(control) && this.hits(control, mx, my)) return control;
        }
        return null;
    }

    private void toggleRecording() {
        if (this.defense.isRecording()) this.defense.cancelRecording();
        else this.editName(Control.RECORD);
    }

    private void openRename() {
        this.editName(Control.RENAME);
    }

    private void delete() {
        if (this.deletePending != this.selected) {
            this.deletePending = this.selected;
            return;
        }
        this.deletePending = null;
        int index = this.defense.orderedPresets().indexOf(this.selected);
        this.error = nonNull(this.defense.editCustomPreset(this.selected, null));
        if (this.error.isEmpty()) {
            List<Preset> order = this.defense.orderedPresets();
            this.select(order.isEmpty() ? null : order.get(Math.max(0, Math.min(index, order.size() - 1))));
            this.limitScroll(order.size());
        }
    }

    private void duplicate() {
        String root = this.selected.name;
        for (int i = 2; i <= 65; i++) {
            String suffix = " (" + i + ")";
            String name = root.substring(0, Math.min(root.length(), 32 - suffix.length())) + suffix;
            this.error = nonNull(this.defense.duplicatePreset(this.selected, name));
            if (this.error.equals("That name is already used.")
                    || this.error.equals("That preset name is already in the file.")) continue;
            if (this.error.isEmpty()) {
                this.selectByName(name);
                this.scroll = Math.max(0, this.defense.orderedPresets().size() - VIEW_ROWS);
            }
            return;
        }
        this.error = "No available copy name.";
    }

    void key(char ch, int code) {
        if (code == Keyboard.KEY_ESCAPE) {
            if (this.nameAction == null) close(this.owner);
            else this.cancelName();
        } else if (this.nameAction != null) {
            if (code == Keyboard.KEY_RETURN || code == Keyboard.KEY_NUMPADENTER) this.confirmName();
            else if (this.input.keyPressed(ch, code)) this.error = "";
        }
    }

    private void editName(Control action) {
        this.nameAction = action;
        this.deletePending = null;
        this.error = "";
        this.input.setText(action == Control.RENAME ? this.selected.name : "");
        this.input.setFocused(true);
    }

    private void cancelName() {
        this.nameAction = null;
        this.input.setFocused(false);
        this.error = "";
    }

    private void confirmName() {
        String name = this.input.getText().trim();
        if (this.nameAction == Control.RENAME) {
            this.error = nonNull(this.defense.editCustomPreset(this.selected, name));
            if (this.error.isEmpty()) {
                this.selectByName(name);
                this.cancelName();
            }
        } else {
            this.error = nonNull(this.defense.beginRecording(name));
            if (this.error.isEmpty()) {
                close(this.owner);
                this.mc.openScreen(null);
            }
        }
    }

    private void selectByName(String name) {
        this.defense.orderedPresets().stream()
                .filter(p -> p.name.equals(name))
                .findFirst()
                .ifPresent(this::select);
    }

    private void limitScroll(int size) {
        this.scroll = Math.max(0, Math.min(this.scroll, size - VIEW_ROWS));
    }

    private float rowY(int row) {
        return this.y + LIST_Y + (row - this.scroll) * ROW;
    }

    private boolean isReordering(float mouseY, List<Preset> order) {
        return this.dragged != null && Math.abs(mouseY - this.dragY) > 4 && !order.isEmpty();
    }

    private int dropIndex(float mouseY, int count) {
        return Math.max(0, Math.min(count - 1, this.scroll + (int) Math.floor((mouseY - this.y - LIST_Y) / ROW)));
    }

    private float mouseX() {
        return (Mouse.getX() + .5F) / new Window(this.mc).getScale() / this.scale;
    }

    private float mouseY() {
        return (this.mc.height - Mouse.getY() - .5F) / new Window(this.mc).getScale() / this.scale;
    }

    private void card(float x, float y, float w, float h) {
        if (this.cat) {
            round(x, y, w, h, 10, this.panel);
        } else {
            RenderUtils.drawRoundedGradientOutlinedRectangle(
                    x, y, x + w, y + h, 10, this.panel, 0xFF516395, 0xFF614385);
        }
    }

    private void previewFrame(float x, float y, float w, float h) {
        if (this.cat) {
            round(x, y, w, h, 5, boost(this.panel, 9));
            round(x + 1, y + 1, w - 2, h - 2, 4, this.field);
        } else {
            rect(x, y, x + w, y + h, 0xFF343447);
            rect(x + 1, y + 1, x + w - 1, y + h - 1, this.field);
        }
    }

    private boolean enabled(Control control) {
        return !control.needsCustom() || this.selected != null && this.selected.custom;
    }

    private boolean hits(Control control, float mx, float my) {
        return over(mx, my, this.x + control.x, this.y + control.y, control.width, BUTTON_HEIGHT);
    }

    private void drawButton(Control control, float mx, float my) {
        float x = this.x + control.x, y = this.y + control.y, w = control.width;
        boolean enabled = this.enabled(control), hovered = enabled && this.hits(control, mx, my);
        String label = control.label;
        if (control == Control.RECORD && this.defense.isRecording()) label = "Cancel recording";
        if (control == Control.DELETE && this.deletePending != null) label = "Confirm?";
        if (control == Control.CONFIRM && this.nameAction == Control.RENAME) label = "Save";
        if (this.cat) {
            round(x, y, w, BUTTON_HEIGHT, 9, hovered ? this.accent : this.raised);
            int color = hovered ? BigCatGui.contrastOn(this.accent) : enabled ? this.text : this.dim;
            this.label(label, x + 5, y + 5, w - 10, color, this.font);
        } else {
            if (hovered) rect(x, y, x + w, y + BUTTON_HEIGHT, this.raised);
            this.label("[=] " + label, x + 3, y + 5, w - 6, enabled ? this.text : 0xFF77777D, this.font);
        }
    }

    private void hint(String fallback, float x, float y, float width) {
        boolean ok = this.error.isEmpty();
        this.label(ok ? fallback : this.error, x, y, width, ok ? this.dim : 0xFFFFAC8E, this.font);
    }

    private void label(String label, float x, float y, float w, int color, FeralFontRenderer renderer) {
        this.label(label, x, y, w, color, renderer, renderer == this.title ? 15 : 10);
    }

    private void label(String label, float x, float y, float w, int color, FeralFontRenderer renderer, int maxHeight) {
        if (renderer == null) {
            this.mc.textRenderer.drawWithShadow(this.mc.textRenderer.trim(label, (int) w), x, y, color);
            return;
        }
        int top = renderer.getTextTopOffset();
        float size = Math.min(1F, (float) maxHeight / Math.max(1, renderer.getTextBottomOffset() - top));
        GlStateManager.pushMatrix();
        try {
            GlStateManager.translatef(x, y - top * size, 0);
            GlStateManager.scalef(size, size, 1);
            renderer.drawString(renderer.fit(label, w / size), 0, 0, color);
        } finally {
            GlStateManager.popMatrix();
        }
    }

    private static String nonNull(String text) {
        return text == null ? "" : text;
    }

    private static boolean over(float x, float y, float left, float top, float w, float h) {
        return x >= left && x < left + w && y >= top && y < top + h;
    }

    private static void round(float x, float y, float w, float h, float radius, int color) {
        RenderUtils.drawRoundedRectangle(x, y, x + w, y + h, radius, color);
    }

    private static void rect(float left, float top, float right, float bottom, int color) {
        RenderUtils.drawRect(left, top, right, bottom, color);
    }

    private static int opaque(int color) {
        return color | 0xFF000000;
    }

    private static int boost(int color, int amount) {
        return 0xFF000000
                | Math.min(255, (color >> 16 & 255) + amount) << 16
                | Math.min(255, (color >> 8 & 255) + amount) << 8
                | Math.min(255, (color & 255) + amount);
    }
}
