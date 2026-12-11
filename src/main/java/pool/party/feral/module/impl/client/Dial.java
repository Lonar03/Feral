// Ported from Raven bS (beta 17), modified for Feral: slices link to modules, settings, profiles and commands
package pool.party.feral.module.impl.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.DefaultVertexFormat;
import net.minecraft.client.render.vertex.Tesselator;
import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;
import pool.party.feral.Feral;
import pool.party.feral.clickgui.BigCatGui;
import pool.party.feral.mixin.impl.accessor.IAccessorMouseHelper;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.render.HUD;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents.SubscribeEvent;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.Phase;
import pool.party.feral.platform.ornithe.ForgeEvents.TickEvent.RenderTickEvent;
import pool.party.feral.utility.DialSlice;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Theme;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.font.FeralFontRenderer;
import pool.party.feral.utility.font.FontManager;
import pool.party.feral.utility.shader.BlurUtils;

/** Radial menu: hold the key, flick the mouse to a slice, release. */
public class Dial extends Module {
    public static final int MAX_SLICES = 8;
    public static final int MAX_NAME_LENGTH = 32;
    /** Marks linked modules and settings in both ClickGUI styles. */
    public static final int LINK_COLOR = 0xFFFFC83D;

    private static final int MIN_SEGMENTS = 4;
    private static final float MAX_CURSOR = 40.0F;
    /** The cursor covers far fewer pixels per degree than the camera, so plain camera speed feels slow. */
    private static final float BASE_SPEED = 2.5F;

    // Ring and text sizes at 1x
    private static final float INNER = 34.0F;
    private static final float OUTER = 70.0F;
    private static final float GAP = 3.0F;
    private static final float NAME_HEIGHT = 6.5F;
    private static final float SUB_HEIGHT = 4.5F;
    private static final float LINE_GAP = 2.0F;
    /** Text that doesn't fit its slice shrinks to this much of the normal size before it gets cut off. */
    private static final float MIN_SHRINK = 0.65F;

    private static final float OPEN_TIME = 120.0F;
    private static final long DEFAULT_TOAST_TIME = 1500L;
    private static final int PANEL_FILL = new Color(0, 0, 0, 110).getRGB();
    private static final int HOVER_FILL = new Color(0, 0, 0, 165).getRGB();
    private static final int OUTLINE = new Color(81, 99, 149).getRGB();
    private static final int OUTLINE2 = new Color(97, 67, 133).getRGB();
    private static final int SUB_COLOR = new Color(170, 170, 170).getRGB();
    private static final int MISSING_COLOR = new Color(105, 105, 105).getRGB();

    /** Entries scripts offer; they only show up in the ring once the user links them. */
    private static final List<ScriptEntry> SCRIPT_ENTRIES = new CopyOnWriteArrayList<>();

    private static String toastOwner;
    private static ToastRenderer toastRenderer;
    private static long toastDuration = DEFAULT_TOAST_TIME;
    private static String pendingToastText;

    private final KeySetting key;
    private static boolean keyHintShown;
    private final SliderSetting font;
    private final SliderSetting blur;
    private final SliderSetting size;
    private final SliderSetting textSize;
    private final SliderSetting deadZone;
    private final SliderSetting sensitivity;
    private final SliderSetting autoClose;
    private final ButtonSetting showDescription;
    private final ButtonSetting showToast;
    private final ButtonSetting stateColors;
    private final ColorSetting onColor;
    private final ColorSetting offColor;
    private final ColorSetting dialColor;
    private final ColorSetting oldColor;

    private final List<String> slices = new ArrayList<>();
    /** Slice id -> name the user gave it. */
    private final Map<String, String> names = new HashMap<>();

    private List<DialSlice> visible = Collections.emptyList();
    private DialSlice picked;
    private boolean open;
    private boolean prevDown;
    private float cursorX;
    private float cursorY;
    private int hovered = -1;
    private long openedAt;
    private long selectedAt;
    private long toastAt;
    private String toastName = "";
    private String toastText = "";
    private DialSlice.Tone toastTone = DialSlice.Tone.NONE;
    private String toastScript;

    public Dial() {
        super("Dial", Module.category.client);
        this.registerSetting(new DescriptionSetting("Set a Key, hold it, flick the mouse to a slice, let go"));
        this.registerSetting(new DescriptionSetting("Right click a setting to link it, middle click a module"));
        this.registerSetting(new DescriptionSetting("Type .dial help in chat for the rest"));
        this.registerSetting(new ButtonSetting("Edit dial", () -> mc.openScreen(new EditScreen())));
        this.registerSetting(this.font = FontManager.createFontSetting("Font"));
        this.registerSetting(this.blur = new SliderSetting("Background blur", "%", 40.0, 0.0, 100.0, 1.0));
        this.registerSetting(this.size = new SliderSetting("Size", "x", 1.0, 0.5, 2.0, 0.05));
        this.registerSetting(this.textSize = new SliderSetting("Text size", "x", 1.0, 0.5, 2.0, 0.05));
        this.registerSetting(this.deadZone = new SliderSetting("Dead zone", 8.0, 2.0, 30.0, 1.0));
        this.registerSetting(this.sensitivity = new SliderSetting("Sensitivity", "x", 1.0, 0.25, 3.0, 0.05));
        this.registerSetting(this.autoClose = new SliderSetting("Auto close", "s", true, -1.0, 0.0, 2.0, 0.05));
        this.registerSetting(this.showDescription = new ButtonSetting("Show description", true));
        this.registerSetting(this.showToast = new ButtonSetting("Show toast", true));
        GroupSetting colors = new GroupSetting("Colors");
        this.registerSetting(colors);
        this.registerSetting(this.stateColors = new ButtonSetting(colors, "State colors", true));
        this.registerSetting(this.onColor = new ColorSetting(colors, "On", 85, 255, 85));
        this.registerSetting(this.offColor = new ColorSetting(colors, "Off", 255, 85, 85));
        this.registerSetting(this.dialColor = new ColorSetting(colors, "Dial value", 85, 220, 255));
        this.registerSetting(this.oldColor = new ColorSetting(colors, "Old value", 255, 170, 0));
        this.registerSetting(this.key = new KeySetting("Key", 0));
    }

    /* ---------------------------------------------------------------------- slices */

    public List<String> getSlices() {
        return Collections.unmodifiableList(this.slices);
    }

    public void setSlices(List<String> ids) {
        this.slices.clear();
        for (String id : ids) {
            if (this.slices.size() < MAX_SLICES && !id.isEmpty() && !this.slices.contains(id)) {
                this.slices.add(id);
            }
        }
        this.names.keySet().retainAll(this.slices);
        markUnsaved();
    }

    /** The name the user gave a slice, or null. */
    public String getName(String id) {
        return this.names.get(id);
    }

    /** Renames a slice that's in the Dial; an empty name goes back to the normal one. */
    public void setName(String id, String name) {
        String clean = cleanName(name);
        if (clean.isEmpty()) {
            this.names.remove(id);
        } else if (this.slices.contains(id)) {
            this.names.put(id, clean);
        }
        markUnsaved();
    }

    private static String cleanName(String name) {
        String clean =
                name == null ? "" : name.replaceAll("[\\p{Cntrl}\u00a7]", "").trim();
        return clean.length() > MAX_NAME_LENGTH
                ? clean.substring(0, MAX_NAME_LENGTH).trim()
                : clean;
    }

    private static void markUnsaved() {
        if (Feral.currentProfile != null) {
            Feral.currentProfile.getModule().saved = false;
        }
    }

    private void resolveSlices() {
        this.visible = new ArrayList<>();
        for (String id : this.slices) {
            DialSlice slice = DialSlice.resolve(id);
            slice.customName = this.names.get(id);
            this.visible.add(slice);
        }
    }

    public void saveProfileData(JsonObject data) {
        JsonArray array = new JsonArray();
        for (String id : this.slices) {
            array.add(new JsonPrimitive(id));
        }
        data.add("slices", array);
        JsonObject named = new JsonObject();
        this.names.forEach(named::addProperty);
        data.add("names", named);
    }

    /** @param data the profile's Dial data, null when the profile has none: slices never leak between profiles. */
    public void loadProfileData(JsonObject data) {
        DialSlice.forgetOriginals();
        this.slices.clear();
        this.names.clear();
        if (data != null && data.has("slices") && data.get("slices").isJsonArray()) {
            for (JsonElement element : data.getAsJsonArray("slices")) {
                if (element.isJsonPrimitive() && this.slices.size() < MAX_SLICES) {
                    this.slices.add(element.getAsString());
                }
            }
        }
        if (data != null && data.has("names") && data.get("names").isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry :
                    data.getAsJsonObject("names").entrySet()) {
                String name = entry.getValue().isJsonPrimitive()
                        ? cleanName(entry.getValue().getAsString())
                        : "";
                if (!name.isEmpty() && this.slices.contains(entry.getKey())) {
                    this.names.put(entry.getKey(), name);
                }
            }
        }
    }

    public static boolean isLinked(Module module) {
        Dial dial = ModuleManager.dial;
        return dial != null && !dial.slices.isEmpty() && dial.slices.contains(DialSlice.idOf(module));
    }

    /** True when any slice (cycle, flip or a fixed value) uses this setting. */
    public static boolean isLinked(Module module, Setting setting) {
        Dial dial = ModuleManager.dial;
        if (dial == null || dial.slices.isEmpty()) {
            return false;
        }
        String id = DialSlice.idOf(module, setting);
        for (String slice : dial.slices) {
            if (slice.startsWith(id) && (slice.length() == id.length() || slice.charAt(id.length()) == '=')) {
                return true;
            }
        }
        return false;
    }

    public static boolean isLinked(Module module, SliderSetting slider, double value) {
        Dial dial = ModuleManager.dial;
        return dial != null && !dial.slices.isEmpty() && dial.slices.contains(DialSlice.idOf(module, slider, value));
    }

    /** ClickGUI: links or unlinks a module (or profile). */
    public static void toggleLink(Module module) {
        toggleLink(DialSlice.resolve(DialSlice.idOf(module)), null, module.getName());
    }

    /** ClickGUI, setting name: flip/cycle slice. A number has nothing to cycle, so it links its current value. */
    public static void toggleLink(Module module, Setting setting) {
        if (setting instanceof SliderSetting && !((SliderSetting) setting).isString) {
            toggleLink(module, (SliderSetting) setting, ((SliderSetting) setting).getInput());
        } else {
            toggleLink(DialSlice.resolve(DialSlice.idOf(module, setting)), setting, setting.getName());
        }
    }

    /** ClickGUI, option or value: slice that sets exactly this value. */
    public static void toggleLink(Module module, SliderSetting slider, double value) {
        toggleLink(DialSlice.resolve(DialSlice.idOf(module, slider, value)), slider, slider.getName());
    }

    private static void toggleLink(DialSlice slice, Setting expected, String name) {
        Dial dial = ModuleManager.dial;
        // A second setting with the same profile key would resolve to the first one
        if (slice.kind == DialSlice.Kind.MISSING || slice.setting != expected) {
            notify(name + " can't be linked to Dial", false);
            return;
        }
        List<String> ids = new ArrayList<>(dial.slices);
        if (ids.remove(slice.id)) {
            dial.setSlices(ids);
            notify("Removed " + slice.label() + " from Dial", false);
        } else if (ids.size() >= MAX_SLICES) {
            notify("Dial is full (" + MAX_SLICES + " slices)", false);
        } else {
            ids.add(slice.id);
            dial.setSlices(ids);
            notify(
                    "Added " + slice.label() + " to Dial"
                            + (!dial.isEnabled() ? " (Dial is off)" : !dial.hasKey() ? " (no Dial key set)" : ""),
                    true);
        }
    }

    private static void notify(String text, boolean good) {
        if (HUD.areNotificationsEnabled()) {
            BigCatGui.INSTANCE.pushMessage(text, good);
        } else {
            Utils.sendMessage("&7" + text);
        }
    }

    /* ------------------------------------------------------------------ script API */

    public static void add(String owner, String name, String description, Runnable action) {
        if (name != null && !name.trim().isEmpty() && action != null) {
            SCRIPT_ENTRIES.add(new ScriptEntry(owner, name.trim(), description, action));
        }
    }

    public static void remove(String owner, String name) {
        String trimmed = name == null ? "" : name.trim();
        SCRIPT_ENTRIES.removeIf(entry -> entry.owner.equals(owner) && entry.name.equalsIgnoreCase(trimmed));
    }

    public static void clear(String owner) {
        SCRIPT_ENTRIES.removeIf(entry -> entry.owner.equals(owner));
    }

    public static List<String> names(String owner) {
        List<String> names = new ArrayList<>();
        for (ScriptEntry entry : SCRIPT_ENTRIES) {
            if (entry.owner.equals(owner)) {
                names.add(entry.name);
            }
        }
        return names;
    }

    /** Entries of every enabled script. */
    public static List<ScriptEntry> activeEntries() {
        List<ScriptEntry> entries = new ArrayList<>(SCRIPT_ENTRIES);
        entries.removeIf(entry -> !isOwnerActive(entry.owner));
        return entries;
    }

    /** @param id "script name/entry name"; null when that script is off or no longer has the entry. */
    public static ScriptEntry findEntry(String id) {
        for (ScriptEntry entry : SCRIPT_ENTRIES) {
            if (entry.id().equalsIgnoreCase(id) && isOwnerActive(entry.owner)) {
                return entry;
            }
        }
        return null;
    }

    public static String getHovered() {
        Dial dial = ModuleManager.dial;
        return isOpen() && dial.hovered >= 0 && dial.hovered < dial.visible.size()
                ? dial.visible.get(dial.hovered).title()
                : "";
    }

    public static boolean isOpen() {
        Dial dial = ModuleManager.dial;
        return dial != null && dial.isEnabled() && dial.open;
    }

    public static void setToast(String owner, ToastRenderer renderer) {
        claimToast(owner);
        toastRenderer = renderer;
    }

    public static void setToastDuration(String owner, long millis) {
        claimToast(owner);
        toastDuration = Math.max(100L, Math.min(10000L, millis));
    }

    private static void claimToast(String owner) {
        if (!owner.equals(toastOwner)) {
            toastOwner = owner;
            toastRenderer = null;
            toastDuration = DEFAULT_TOAST_TIME;
        }
    }

    public static void setToastText(String text) {
        pendingToastText = text;
    }

    public static void resetToast(String owner) {
        if (owner.equals(toastOwner)) {
            claimToast("");
        }
    }

    private static boolean isOwnerActive(String owner) {
        if (Feral.scriptManager != null) {
            for (Module module : Feral.scriptManager.scripts.values()) {
                // The owner is the script's scriptName, which drops the outer parts of names with underscores
                if (owner.equals(module.getName()) || owner.equals(Utils.extractFileName(module.getName()))) {
                    return module.isEnabled();
                }
            }
        }
        return false;
    }

    /* ----------------------------------------------------------------------- input */

    @Override
    public void onEnable() {
        // Once per session, so loading a profile with Dial on doesn't keep repeating it
        if (!this.hasKey() && !keyHintShown && Utils.nullCheck()) {
            keyHintShown = true;
            Utils.sendModuleMessage(
                    this, "&7No key set yet. Set &bKey &7in the Dial module, then hold it to open the dial.");
        }
    }

    /** Whether a key to open the dial is set (none by default). */
    public boolean hasKey() {
        return this.key.getKey() != 0;
    }

    @Override
    public void onDisable() {
        this.close(false);
        this.prevDown = false;
        this.picked = null;
    }

    /** Steers the open ring with the mouse instead of the camera. */
    public static boolean captureMouse(Minecraft mc) {
        if (!isOpen() || !mc.focused || mc.screen != null) {
            return false;
        }
        mc.mouse.tick();
        IAccessorMouseHelper mouse = (IAccessorMouseHelper) mc.mouse;
        ModuleManager.dial.onMouseDelta(mouse.getDeltaX(), mouse.getDeltaY(), mc.options.mouseSensitivity);
        return true;
    }

    private void onMouseDelta(int dx, int dy, float mouseSensitivity) {
        float sens = mouseSensitivity * 0.6F + 0.2F;
        float mult = sens * sens * sens * 8.0F * 0.15F * BASE_SPEED * (float) this.sensitivity.getInput();
        this.cursorX += dx * mult;
        this.cursorY -= dy * mult;
        float length = (float) Math.sqrt(this.cursorX * this.cursorX + this.cursorY * this.cursorY);
        if (length > MAX_CURSOR) {
            this.cursorX = this.cursorX / length * MAX_CURSOR;
            this.cursorY = this.cursorY / length * MAX_CURSOR;
            length = MAX_CURSOR;
        }

        int next = -1;
        if (length >= this.deadZone.getInput()) {
            next = this.segmentAt(this.cursorX, this.cursorY);
        }

        if (next != this.hovered) {
            this.hovered = next;
            this.selectedAt = next >= 0 && next < this.visible.size() ? System.currentTimeMillis() : 0L;
        }
    }

    /** Segment in the direction of a point relative to the ring's center. */
    private int segmentAt(float x, float y) {
        int count = Math.max(MIN_SEGMENTS, this.visible.size());
        float span = 360.0F / count;
        double angle = Math.toDegrees(Math.atan2(y, x)) + 90.0 + span / 2.0;
        angle = (angle % 360.0 + 360.0) % 360.0;
        return Math.min(count - 1, (int) (angle / span));
    }

    @SubscribeEvent
    public void onRenderTick(RenderTickEvent event) {
        if (!Utils.nullCheck()) {
            this.close(false);
            this.prevDown = false;
            this.picked = null;
        } else if (event.phase == Phase.START) {
            boolean down = mc.screen == null && this.key.isPressed();
            if (down && !this.prevDown) {
                this.openMenu();
            } else if (!down && this.prevDown) {
                this.close(mc.screen == null);
            }

            this.prevDown = down;
            if (this.open
                    && this.autoClose.getInput() >= 0.0
                    && this.selectedAt > 0L
                    && System.currentTimeMillis() - this.selectedAt >= this.autoClose.getInput() * 1000.0) {
                this.close(true);
            }
        } else if (mc.screen == null && !mc.options.hideGui) {
            Window window = new Window(mc);
            if (this.open) {
                this.renderMenu(window);
            } else {
                this.renderToast(window);
            }
        }
    }

    private void openMenu() {
        this.open = true;
        this.cursorX = 0.0F;
        this.cursorY = 0.0F;
        this.hovered = -1;
        this.selectedAt = 0L;
        this.resolveSlices();
        this.openedAt = System.currentTimeMillis();
    }

    private void close(boolean confirm) {
        if (this.open) {
            this.open = false;
            this.selectedAt = 0L;
            if (confirm && this.hovered >= 0 && this.hovered < this.visible.size()) {
                this.picked = this.visible.get(this.hovered);
            }
            this.hovered = -1;
        }
    }

    /** Runs the pick in the client tick, the same moment module keybinds toggle (packets stay inside the tick). */
    @Override
    public void onUpdate() {
        DialSlice slice = this.picked;
        if (slice == null) {
            return;
        }
        this.picked = null;
        pendingToastText = null;
        String text;
        try {
            text = slice.run();
        } catch (Throwable throwable) {
            Utils.sendMessage("&cDial option '" + slice.title() + "' failed: " + throwable);
            text = slice.title() + " failed";
        }

        ScriptEntry entry = slice.kind == DialSlice.Kind.SCRIPT ? findEntry(slice.id.substring(7)) : null;
        this.toastScript = entry == null ? null : entry.owner;
        this.toastName = slice.title();
        this.toastText = pendingToastText != null ? pendingToastText : text;
        this.toastTone = slice.tone();
        pendingToastText = null;
        this.toastAt = System.currentTimeMillis();
        // Module toggles already send their own HUD notification
        if (slice.kind != DialSlice.Kind.MODULE && HUD.areNotificationsEnabled()) {
            BigCatGui.INSTANCE.pushMessage(this.toastText, slice.kind != DialSlice.Kind.MISSING);
        }
    }

    /* ------------------------------------------------------------------- rendering */

    private FeralFontRenderer renderer(float height) {
        return FontManager.getRendererForPixelHeight(FontManager.getSelectedFont(this.font), height);
    }

    private void renderMenu(Window window) {
        float progress = Math.min(1.0F, (System.currentTimeMillis() - this.openedAt) / OPEN_TIME);
        float ease = 1.0F - (1.0F - progress) * (1.0F - progress) * (1.0F - progress);
        int width = window.getWidth();
        int height = window.getHeight();
        if (this.blur.getInput() > 0.0) {
            BlurUtils.prepareBlur();
            RenderUtils.drawRect(0.0, 0.0, width, height, -1);
            BlurUtils.blurEnd(2, (float) (3.4 * this.blur.getInput() / 100.0) * ease);
        }

        this.renderRing(width, height, ease, -1);
    }

    /** Big sizes stop where the ring and the text below it still fit in {@code height}. */
    private float baseScale(int height) {
        return Math.min((float) this.size.getInput(), (height / 2.0F - 2.0F) / (OUTER + 10.0F + NAME_HEIGHT));
    }

    /** @param selected slice picked in the edit screen, -1 for none */
    private void renderRing(int width, int height, float ease, int selected) {
        float baseScale = this.baseScale(height);
        float scale = baseScale * (0.85F + 0.15F * ease);
        float cx = width / 2.0F;
        float cy = height / 2.0F;
        float inner = INNER * scale;
        float outer = OUTER * scale;
        float gap = GAP * scale;
        int themeColor = scaleAlpha(Theme.getGradient(Theme.DEFAULT_THEME_INDEX, 0.0) | 0xFF000000, ease);
        int segments = Math.max(MIN_SEGMENTS, this.visible.size());
        float span = 360.0F / segments;

        for (int i = 0; i < segments; i++) {
            boolean isHovered = i == this.hovered;
            float start = -90.0F + span * i - span / 2.0F;
            float end = start + span;
            float radius = isHovered ? outer + 4.0F * scale : outer;
            drawSector(cx, cy, inner, radius, start, end, gap, scaleAlpha(isHovered ? HOVER_FILL : PANEL_FILL, ease));
            boolean highlighted = isHovered || i == selected;
            int from = highlighted ? themeColor : scaleAlpha(OUTLINE, ease);
            int to = highlighted ? themeColor : scaleAlpha(OUTLINE2, ease);
            drawSectorOutline(cx, cy, inner, radius, start, end, gap, from, to, highlighted ? 2.0F : 1.5F);
        }

        if (this.hovered >= 0 && this.hovered < segments) {
            float center = -90.0F + span * this.hovered;
            float arc = Math.min(30.0F, span / 3.0F);
            if (this.autoClose.getInput() > 0.0 && this.selectedAt > 0L) {
                float held = System.currentTimeMillis() - this.selectedAt;
                arc = Math.max(1.0F, arc * Math.min(1.0F, held / (float) (this.autoClose.getInput() * 1000.0)));
            }

            drawArc(cx, cy, inner - 3.0F * scale, center - arc, center + arc, themeColor, 2.0F);
        }

        if (this.open) {
            float dotLimit = inner - 7.0F * scale;
            drawDot(
                    cx + this.cursorX / MAX_CURSOR * dotLimit,
                    cy + this.cursorY / MAX_CURSOR * dotLimit,
                    baseScale,
                    ease);
        }
        if (ease < 0.35F) {
            return;
        }

        float labelY = Math.min(cy + outer + 8.0F * scale, height - NAME_HEIGHT * baseScale - 4.0F);
        if (this.visible.isEmpty()) {
            String hint = "Nothing linked yet: right click a setting in the ClickGUI or use "
                    + Feral.commandManager.getPrefix() + "dial";
            drawCentered(this.fitFont(hint, NAME_HEIGHT * baseScale, 1.0F, width - 8.0F), hint, cx, labelY, -1);
        }
        for (int i = 0; i < this.visible.size(); i++) {
            this.renderSliceText(
                    this.visible.get(i), i == this.hovered, -90.0F + span * i, span, cx, cy, baseScale, scale);
        }
        if (this.hovered >= 0 && this.hovered < this.visible.size()) {
            // Names inside the ring can get cut off, so spell the hovered one out below it
            DialSlice slice = this.visible.get(this.hovered);
            String name = slice.label();
            String state = slice.state().isEmpty() ? "" : "  [" + slice.state() + "]";
            FeralFontRenderer labelFont =
                    this.fitFont(name + state, NAME_HEIGHT * baseScale, 3.0F * baseScale, width - 8.0F);
            int color = slice.kind == DialSlice.Kind.MISSING ? MISSING_COLOR : -1;
            drawSegments(labelFont, cx, labelY, new String[] {name, state}, new int[] {
                color, this.toneColor(slice.tone(), color)
            });
        }

        GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    /** Module/group, name and state of one slice. Every line shrinks until it fits the slice's shape. */
    private void renderSliceText(
            DialSlice slice,
            boolean isHovered,
            float centerAngle,
            float span,
            float cx,
            float cy,
            float base,
            float scale) {
        // Sizes use the fully opened ring, so text doesn't change size during the animation or on hover
        float userScale = (float) this.textSize.getInput();
        String title = slice.displayName();
        String state = this.showDescription.isToggled() ? slice.state() : "";
        // A name you picked yourself doesn't need its module above it
        String[] contexts = slice.customName != null ? new String[0] : slice.contexts();
        int subLines = (state.isEmpty() ? 0 : 1) + (contexts.length == 0 ? 0 : 1);
        float needed = NAME_HEIGHT * userScale + subLines * (SUB_HEIGHT * userScale + LINE_GAP);
        float textScale = base * userScale * Math.min(1.0F, (OUTER - INNER) * 0.85F / needed);
        float gap = LINE_GAP * base;

        float shift = (contexts.length == 0 ? 0.0F : 0.5F) - (state.isEmpty() ? 0.0F : 0.5F);
        // A smaller name also makes the lines around it smaller, which moves it to a wider part of the slice
        float nameSize = NAME_HEIGHT * textScale;
        float minNameSize = NAME_HEIGHT * base * MIN_SHRINK;
        FeralFontRenderer nameFont;
        float nameHeight;
        float subSize;
        float subHeight;
        float nameShift;
        float[] row;
        while (true) {
            nameFont = this.renderer(nameSize);
            nameHeight = nameFont.getFontHeight();
            // The other lines don't get smaller than normal just because the name is long
            subSize = Math.min(
                    SUB_HEIGHT * textScale, Math.max(SUB_HEIGHT * base * Math.min(1.0F, userScale), nameSize * 0.7F));
            subHeight = this.renderer(subSize).getFontHeight();
            nameShift = shift * (subHeight + gap);
            row = rowBounds(centerAngle, span, base, nameShift, nameHeight);
            if (nameSize <= minNameSize || nameFont.getStringWidth(title) <= row[1] - row[0]) {
                break;
            }
            nameSize = Math.max(minNameSize, nameSize - 0.5F);
        }
        float subOffset = (nameHeight + subHeight) / 2.0F + gap;

        double radians = Math.toRadians(centerAngle);
        float mid = (INNER + OUTER + (isHovered ? 4.0F : 0.0F)) / 2.0F * scale;
        float x = cx + (float) Math.cos(radians) * mid;
        float y = cy + (float) Math.sin(radians) * mid;
        boolean missing = slice.kind == DialSlice.Kind.MISSING;
        int nameColor = missing ? MISSING_COLOR : isHovered ? -1 : Gui.disabledColor.getRGB();
        int subColor = missing ? MISSING_COLOR : isHovered ? Gui.INFO_COLOR : SUB_COLOR;
        DialSlice.Tone tone = slice.tone();

        String name = nameFont.fit(title, row[1] - row[0]);
        drawCentered(
                nameFont,
                name,
                x + inBounds(row, nameFont.getStringWidth(name)),
                y + nameShift - nameHeight / 2.0F,
                this.toneColor(tone, nameColor));

        if (contexts.length > 0) {
            row = rowBounds(centerAngle, span, base, nameShift - subOffset, subHeight);
            float room = row[1] - row[0];
            String context = contexts[0];
            for (int i = 1; i < contexts.length && this.renderer(subSize).getStringWidth(context) > room; i++) {
                context = contexts[i];
            }
            FeralFontRenderer font = this.fitFont(context, subSize, SUB_HEIGHT * base * MIN_SHRINK, room);
            context = font.fit(context, room);
            float top = y + nameShift - subOffset - font.getFontHeight() / 2.0F;
            drawCentered(font, context, x + inBounds(row, font.getStringWidth(context)), top, subColor);
        }
        if (!state.isEmpty()) {
            row = rowBounds(centerAngle, span, base, nameShift + subOffset, subHeight);
            float room = row[1] - row[0];
            FeralFontRenderer font = this.fitFont(state, subSize, SUB_HEIGHT * base * MIN_SHRINK, room);
            String fitted = font.fit(state, room);
            float stateX = x + inBounds(row, font.getStringWidth(fitted));
            float top = y + nameShift + subOffset - font.getFontHeight() / 2.0F;
            int stateColor = this.toneColor(tone, subColor);
            String next = slice.nextValue();
            String current = next == null ? "" : state.substring(0, state.length() - next.length());
            if (next != null && fitted.startsWith(current)) {
                DialSlice.Tone nextTone = tone == DialSlice.Tone.DIAL ? DialSlice.Tone.OLD : DialSlice.Tone.DIAL;
                drawSegments(
                        font,
                        stateX,
                        top,
                        new String[] {
                            current.substring(0, current.length() - 3), " > ", fitted.substring(current.length())
                        },
                        new int[] {stateColor, subColor, this.toneColor(nextTone, subColor)});
            } else {
                drawCentered(font, fitted, stateX, top, stateColor);
            }
        }
    }

    private int toneColor(DialSlice.Tone tone, int fallback) {
        if (!this.stateColors.isToggled()) {
            return fallback;
        }
        switch (tone) {
            case ON:
                return this.onColor.getColor();
            case OFF:
                return this.offColor.getColor();
            case DIAL:
                return this.dialColor.getColor();
            case OLD:
                return this.oldColor.getColor();
            default:
                return fallback;
        }
    }

    /** The biggest font between the two heights that fits {@code text} in {@code room}. */
    private FeralFontRenderer fitFont(String text, float height, float minHeight, float room) {
        FeralFontRenderer font = this.renderer(height);
        while (height > minHeight && font.getStringWidth(text) > room) {
            height = Math.max(minHeight, height - 0.5F);
            font = this.renderer(height);
        }
        return font;
    }

    /** How far a text row can go left and right inside a slice, relative to the slice's middle. */
    private static float[] rowBounds(float centerAngle, float span, float scale, float rowY, float rowHeight) {
        double radians = Math.toRadians(centerAngle);
        double midX = Math.cos(radians) * (INNER + OUTER) / 2.0 * scale;
        double midY = Math.sin(radians) * (INNER + OUTER) / 2.0 * scale + rowY;
        float[] bounds = new float[2];
        for (int side = 0; side < 2; side++) {
            float step = side == 0 ? -0.5F : 0.5F;
            float x = 0.0F;
            while (Math.abs(x) < OUTER * scale
                    && insideSlice(midX + x + step, midY - rowHeight / 2.0, radians, span, scale)
                    && insideSlice(midX + x + step, midY + rowHeight / 2.0, radians, span, scale)) {
                x += step;
            }
            // Never so narrow that the text disappears
            bounds[side] = side == 0 ? Math.min(x, -8.0F * scale) : Math.max(x, 8.0F * scale);
        }
        return bounds;
    }

    private static boolean insideSlice(double x, double y, double centerRadians, float span, float scale) {
        double padding = 2.0 * scale;
        double radius = Math.sqrt(x * x + y * y);
        if (radius < INNER * scale + padding || radius > OUTER * scale - padding) {
            return false;
        }
        double angle = Math.abs(Math.IEEEremainder(Math.atan2(y, x) - centerRadians, Math.PI * 2));
        // Distance to the slice's straight side
        return radius * Math.sin(Math.toRadians(span / 2.0F) - angle) > GAP * scale / 2.0 + padding;
    }

    /** Moves centered text sideways just enough to stay inside the row. */
    private static float inBounds(float[] row, float textWidth) {
        float half = textWidth / 2.0F;
        if (half * 2.0F >= row[1] - row[0]) {
            return (row[0] + row[1]) / 2.0F;
        }
        return Math.max(row[0] + half, Math.min(row[1] - half, 0.0F));
    }

    private static void drawSegments(FeralFontRenderer font, float x, float y, String[] texts, int[] colors) {
        float width = 0.0F;
        for (String text : texts) {
            width += font.getStringWidth(text);
        }
        x -= width / 2.0F;
        for (int i = 0; i < texts.length; i++) {
            font.drawString(texts[i], x, y, colors[i], true);
            x += font.getStringWidth(texts[i]);
        }
    }

    private static void drawCentered(FeralFontRenderer font, String text, float x, float y, int color) {
        font.drawString(text, x - font.getStringWidth(text) / 2.0F, y, color, true);
    }

    private void renderToast(Window window) {
        if (!this.showToast.isToggled() || this.toastAt == 0L) {
            return;
        }
        // A script's own toast style only applies to that script's entries
        boolean custom = this.toastScript != null && this.toastScript.equals(toastOwner);
        long elapsed = System.currentTimeMillis() - this.toastAt;
        long duration = custom ? toastDuration : DEFAULT_TOAST_TIME;
        if (elapsed > duration) {
            this.toastAt = 0L;
            return;
        }
        if (custom && toastRenderer != null) {
            try {
                toastRenderer.render(this.toastName, (float) elapsed / duration, window.getWidth(), window.getHeight());
            } catch (Throwable throwable) {
                Utils.sendMessage("&cDial toast failed: " + throwable);
                toastRenderer = null;
            }
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            return;
        }

        float alpha = Math.min(1.0F, (duration - elapsed) / 300.0F);
        if (alpha < 0.15F) {
            return;
        }
        FeralFontRenderer toastFont = this.fitFont(this.toastText, 9.0F, 4.0F, window.getWidth() - 20.0F);
        float textWidth = toastFont.getStringWidth(this.toastText);
        float cx = window.getWidth() / 2.0F;
        float top = window.getHeight() / 2.0F + 16.0F;
        RenderUtils.drawRoundedGradientOutlinedRectangle(
                cx - textWidth / 2.0F - 6.0F,
                top,
                cx + textWidth / 2.0F + 6.0F,
                top + toastFont.getFontHeight() + 8.0F,
                8.0F,
                scaleAlpha(PANEL_FILL, alpha),
                scaleAlpha(OUTLINE, alpha),
                scaleAlpha(OUTLINE2, alpha));
        drawCentered(toastFont, this.toastText, cx, top + 4.0F, scaleAlpha(this.toneColor(this.toastTone, -1), alpha));
        GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static void drawDot(float x, float y, float radius, float alpha) {
        int steps = 24;
        beginShapes();
        Tesselator tessellator = Tesselator.getInstance();
        BufferBuilder wr = tessellator.getBuffer();
        wr.begin(GL11.GL_TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR);
        vertex(wr, x - radius * 0.3F, y - radius * 0.3F, scaleAlpha(-1, alpha));

        for (int s = 0; s <= steps; s++) {
            double angle = (Math.PI * 2) * s / steps;
            float shade = (float) (0.5 + 0.5 * Math.cos(angle - Math.toRadians(225.0)));
            int c = (int) (150.0F + 60.0F * shade);
            vertex(
                    wr,
                    x + Math.cos(angle) * radius,
                    y + Math.sin(angle) * radius,
                    scaleAlpha(0xFF000000 | c << 16 | c << 8 | c, alpha));
        }

        tessellator.end();
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glLineWidth(1.0F);
        wr.begin(GL11.GL_LINE_LOOP, DefaultVertexFormat.POSITION_COLOR);

        for (int s = 0; s < steps; s++) {
            double angle = (Math.PI * 2) * s / steps;
            vertex(
                    wr,
                    x + Math.cos(angle) * radius,
                    y + Math.sin(angle) * radius,
                    scaleAlpha(Integer.MIN_VALUE, alpha));
        }

        tessellator.end();
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        endShapes();
    }

    private static int scaleAlpha(int color, float factor) {
        int alpha = (int) ((color >>> 24 & 0xFF) * Math.max(0.0F, Math.min(1.0F, factor)));
        return color & 16777215 | alpha << 24;
    }

    private static void beginShapes() {
        GlStateManager.enableBlend();
        GlStateManager.disableTexture();
        GlStateManager.disableAlphaTest();
        GlStateManager.blendFuncSeparate(770, 771, 1, 0);
        GlStateManager.shadeModel(GL11.GL_SMOOTH);
    }

    private static void endShapes() {
        GlStateManager.shadeModel(GL11.GL_FLAT);
        GlStateManager.enableAlphaTest();
        GlStateManager.enableTexture();
        GlStateManager.disableBlend();
        GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static void vertex(BufferBuilder wr, double x, double y, int color) {
        wr.vertex(x, y, 0.0)
                .color(color >> 16 & 0xFF, color >> 8 & 0xFF, color & 0xFF, color >>> 24 & 0xFF)
                .nextVertex();
    }

    private static void drawSector(
            float cx, float cy, float inner, float outer, float start, float end, float gap, int color) {
        float outerInset = (float) Math.toDegrees(gap / 2.0F / outer);
        float innerInset = (float) Math.toDegrees(gap / 2.0F / inner);
        int steps = 32;
        beginShapes();
        Tesselator tessellator = Tesselator.getInstance();
        BufferBuilder wr = tessellator.getBuffer();
        wr.begin(GL11.GL_TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);

        for (int s = 0; s <= steps; s++) {
            float f = (float) s / steps;
            double outerAngle = Math.toRadians(start + outerInset + (end - start - 2.0F * outerInset) * f);
            double innerAngle = Math.toRadians(start + innerInset + (end - start - 2.0F * innerInset) * f);
            vertex(wr, cx + Math.cos(outerAngle) * outer, cy + Math.sin(outerAngle) * outer, color);
            vertex(wr, cx + Math.cos(innerAngle) * inner, cy + Math.sin(innerAngle) * inner, color);
        }

        tessellator.end();
        endShapes();
    }

    private static void drawSectorOutline(
            float cx,
            float cy,
            float inner,
            float outer,
            float start,
            float end,
            float gap,
            int colorStart,
            int colorEnd,
            float lineWidth) {
        float outerInset = (float) Math.toDegrees(gap / 2.0F / outer);
        float innerInset = (float) Math.toDegrees(gap / 2.0F / inner);
        int steps = 32;
        beginShapes();
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glLineWidth(lineWidth);
        Tesselator tessellator = Tesselator.getInstance();
        BufferBuilder wr = tessellator.getBuffer();
        wr.begin(GL11.GL_LINE_LOOP, DefaultVertexFormat.POSITION_COLOR);

        for (int s = 0; s <= steps; s++) {
            float f = (float) s / steps;
            double angle = Math.toRadians(start + outerInset + (end - start - 2.0F * outerInset) * f);
            vertex(wr, cx + Math.cos(angle) * outer, cy + Math.sin(angle) * outer, lerp(colorStart, colorEnd, f));
        }

        for (int s = steps; s >= 0; s--) {
            float f = (float) s / steps;
            double angle = Math.toRadians(start + innerInset + (end - start - 2.0F * innerInset) * f);
            vertex(wr, cx + Math.cos(angle) * inner, cy + Math.sin(angle) * inner, lerp(colorStart, colorEnd, f));
        }

        tessellator.end();
        GL11.glLineWidth(1.0F);
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        endShapes();
    }

    private static void drawArc(float cx, float cy, float radius, float start, float end, int color, float lineWidth) {
        int steps = 24;
        beginShapes();
        GL11.glEnable(GL11.GL_LINE_SMOOTH);
        GL11.glLineWidth(lineWidth);
        Tesselator tessellator = Tesselator.getInstance();
        BufferBuilder wr = tessellator.getBuffer();
        wr.begin(GL11.GL_LINE_STRIP, DefaultVertexFormat.POSITION_COLOR);

        for (int s = 0; s <= steps; s++) {
            double angle = Math.toRadians(start + (end - start) * s / steps);
            vertex(wr, cx + Math.cos(angle) * radius, cy + Math.sin(angle) * radius, color);
        }

        tessellator.end();
        GL11.glLineWidth(1.0F);
        GL11.glDisable(GL11.GL_LINE_SMOOTH);
        endShapes();
    }

    private static int lerp(int from, int to, float f) {
        int a = (int) ((from >>> 24 & 0xFF) + ((to >>> 24 & 0xFF) - (from >>> 24 & 0xFF)) * f);
        int r = (int) ((from >> 16 & 0xFF) + ((to >> 16 & 0xFF) - (from >> 16 & 0xFF)) * f);
        int g = (int) ((from >> 8 & 0xFF) + ((to >> 8 & 0xFF) - (from >> 8 & 0xFF)) * f);
        int b = (int) ((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * f);
        return a << 24 | r << 16 | g << 8 | b;
    }

    /** Drag a slice onto another to swap them, click one to rename or remove it. */
    private class EditScreen extends Screen {
        /** Room below the ring for the hint, name field and button. */
        private static final int PANEL_HEIGHT = 44;

        private static final float DRAG_DISTANCE = 4.0F;

        private TextFieldWidget nameField;
        private ButtonWidget remove;
        private int selected = -1;
        private int pressed = -1;
        private int pressX;
        private int pressY;
        private boolean dragging;

        @Override
        public void init() {
            Keyboard.enableRepeatEvents(true);
            Dial.this.resolveSlices();
            this.buttons.clear();
            int left = this.width / 2 - 110;
            int top = this.height - 24;
            this.nameField = new TextFieldWidget(0, this.textRenderer, left + 1, top + 1, 148, 18);
            this.nameField.setMaxLength(MAX_NAME_LENGTH);
            this.buttons.add(this.remove = new ButtonWidget(1, left + 155, top, 65, 20, "Remove"));
            this.select(this.selected);
        }

        @Override
        public void removed() {
            Keyboard.enableRepeatEvents(false);
            Dial.this.hovered = -1;
        }

        private void select(int index) {
            this.selected = index < Dial.this.visible.size() ? index : -1;
            this.remove.active = this.selected >= 0;
            String name = this.selected < 0 ? null : Dial.this.visible.get(this.selected).customName;
            this.nameField.setText(name == null ? "" : name);
            this.nameField.setFocused(this.selected >= 0);
        }

        /** Segment under the mouse, also the empty ones. */
        private int segmentUnder(int mouseX, int mouseY) {
            int ringHeight = this.height - PANEL_HEIGHT;
            float scale = Dial.this.baseScale(ringHeight);
            float x = mouseX - this.width / 2.0F;
            float y = mouseY - ringHeight / 2.0F;
            double distance = Math.sqrt(x * x + y * y);
            return distance < INNER * scale || distance > (OUTER + 4.0F) * scale ? -1 : Dial.this.segmentAt(x, y);
        }

        @Override
        public void render(int mouseX, int mouseY, float partialTicks) {
            this.renderBackground();
            Dial.this.hovered = this.segmentUnder(mouseX, mouseY);
            Dial.this.renderRing(this.width, this.height - PANEL_HEIGHT, 1.0F, this.selected);
            // The hotbar is right behind the hint and the name field
            fill(0, this.height - PANEL_HEIGHT, this.width, this.height, 0xE0101010);
            String hint = this.selected < 0
                    ? "Drag a slice onto another to swap them, click one to rename or remove it"
                    : "Type a new name, or leave it empty for the normal one";
            FeralFontRenderer hintFont = Dial.this.fitFont(hint, 7.0F, 4.0F, this.width - 8.0F);
            drawCentered(hintFont, hint, this.width / 2.0F, this.height - 36.0F, SUB_COLOR);
            if (this.dragging) {
                DialSlice slice = Dial.this.visible.get(this.pressed);
                drawCentered(Dial.this.renderer(NAME_HEIGHT), slice.displayName(), mouseX, mouseY - 12.0F, -1);
            }
            GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            if (this.selected >= 0) {
                this.nameField.render();
            }
            super.render(mouseX, mouseY, partialTicks);
        }

        @Override
        public void tick() {
            this.nameField.tick();
        }

        @Override
        protected void keyPressed(char typedChar, int keyCode) {
            if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                this.select(-1);
            } else if (this.selected >= 0 && this.nameField.keyPressed(typedChar, keyCode)) {
                String id = Dial.this.slices.get(this.selected);
                if (!cleanName(this.nameField.getText()).equals(cleanName(Dial.this.getName(id)))) {
                    Dial.this.setName(id, this.nameField.getText());
                    Dial.this.resolveSlices();
                }
            } else {
                super.keyPressed(typedChar, keyCode);
            }
        }

        @Override
        protected void buttonClicked(ButtonWidget button) {
            if (button == this.remove && this.selected >= 0) {
                List<String> ids = new ArrayList<>(Dial.this.slices);
                ids.remove(this.selected);
                Dial.this.setSlices(ids);
                Dial.this.resolveSlices();
                this.select(-1);
            }
        }

        @Override
        protected void mouseClicked(int mouseX, int mouseY, int button) {
            super.mouseClicked(mouseX, mouseY, button);
            if (button != 0) {
                return;
            }
            if (this.selected >= 0) {
                this.nameField.mouseClicked(mouseX, mouseY, button);
            }
            int segment = this.segmentUnder(mouseX, mouseY);
            this.pressed = segment < Dial.this.visible.size() ? segment : -1;
            this.pressX = mouseX;
            this.pressY = mouseY;
            if (this.pressed >= 0) {
                this.select(this.pressed);
            } else if (mouseY < this.height - PANEL_HEIGHT) {
                this.select(-1);
            }
        }

        @Override
        protected void mouseDragged(int mouseX, int mouseY, int button, long timeSinceLastClick) {
            if (this.pressed >= 0 && Math.hypot(mouseX - this.pressX, mouseY - this.pressY) >= DRAG_DISTANCE) {
                this.dragging = true;
            }
        }

        @Override
        protected void mouseReleased(int mouseX, int mouseY, int button) {
            super.mouseReleased(mouseX, mouseY, button);
            if (button != 0) {
                return;
            }
            int target = this.dragging ? this.segmentUnder(mouseX, mouseY) : -1;
            if (target >= 0 && target < Dial.this.slices.size() && target != this.pressed) {
                List<String> ids = new ArrayList<>(Dial.this.slices);
                Collections.swap(ids, this.pressed, target);
                Dial.this.setSlices(ids);
                Dial.this.resolveSlices();
                this.select(target);
            }
            this.dragging = false;
            this.pressed = -1;
        }

        @Override
        public boolean shouldPauseGame() {
            return false;
        }
    }

    /** An option a script registered with {@code dial.add}. */
    public static final class ScriptEntry {
        public final String owner;
        public final String name;
        public final String description;
        public final Runnable action;

        private ScriptEntry(String owner, String name, String description, Runnable action) {
            this.owner = owner;
            this.name = name;
            this.description = description == null ? "" : description;
            this.action = action;
        }

        public String id() {
            return this.owner + "/" + this.name;
        }
    }

    @FunctionalInterface
    public interface ToastRenderer {
        void render(String name, float progress, int width, int height);
    }
}
