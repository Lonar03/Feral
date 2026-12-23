package pool.party.feral.module.impl.render;

import com.google.gson.JsonParseException;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import javax.imageio.ImageIO;
import net.minecraft.client.render.Culler;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.item.ItemModelShaper;
import net.minecraft.client.render.model.block.BakedModel;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.texture.TextureAtlasSprite;
import net.minecraft.client.resource.Resource;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.PotionItem;
import net.minecraft.item.SpawnEggItem;
import net.minecraft.resource.Identifier;
import net.minecraft.text.StringUtils;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GLContext;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.GroupSetting;
import pool.party.feral.module.setting.impl.ItemListSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.OverlayEntityScans;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.WorldEntityScan.Kind;
import pool.party.feral.utility.font.FeralFontRenderer;
import pool.party.feral.utility.font.FontManager;
import pool.party.feral.utility.font.MinecraftFontAdapter;
import pool.party.feral.utility.shader.effects.Shader;

public class ItemESP extends Module {
    private static final Identifier ASCII = new Identifier("textures/font/ascii.png");
    private static final int WHITE = 0xFFFFFFFF;
    private static final int NO_EFFECT = 4;
    // Pairs of X/Y offsets. The last pair draws the foreground over the edge passes.
    private static final float[][] OFFSETS = {
        {-.5f, 0, .5f, 0, 0, -.5f, 0, .5f, 0, 0},
        {.25f, .25f, -.25f, -.25f},
        {.5f, .5f, -.5f, -.5f},
        {-.5f, -.5f, .5f, .5f},
        {0, 0}
    };
    private static final int[] FACES = {0, 2, 3, 1, 4, 5, 7, 6, 0, 1, 5, 4, 2, 3, 7, 6, 0, 2, 6, 4, 1, 3, 7, 5};
    private static final int[] EDGES = {0, 2, 1, 3, 4, 6, 5, 7, 0, 1, 2, 3, 4, 5, 6, 7, 0, 4, 1, 5, 2, 6, 3, 7};
    private static final int[] RESOURCE_COLORS = {0xFF55FF55, 0xFF55FFFF, 0xFFFFD700, WHITE};
    private static final Comparator<Group> BY_HEIGHT = Comparator.comparingDouble(group -> group.y);
    private static final Comparator<DropType> ITEM_ORDER = Comparator.comparingInt((DropType type) -> type.oreOrder)
            .thenComparing(type -> type.key)
            .thenComparingInt(type -> type.dye);
    // Baking creates new sprites on each resource reload.
    private static final Map<TextureAtlasSprite, Integer> TEXTURE_COLORS = new WeakHashMap<>();

    private final GroupSetting display = add(new GroupSetting("Display"));
    private final SliderSetting boxOpacity = add(new SliderSetting(display, "Box Opacity", "%", "Off", 25, 0, 100, 1));
    private final ButtonSetting outline = add(new ButtonSetting(display, "Outline", false));
    private final ButtonSetting autoScale = add(new ButtonSetting(display, "Auto Scale", true));
    private final ButtonSetting itemCount = add(new ButtonSetting(display, "Item Count", true));
    private final SliderSetting scale = add(new SliderSetting(display, "Scale", 1, 0.1, 2, 0.1));
    private final SliderSetting labelMode = add(new SliderSetting(display, "ESP", 0, new String[] {"Number", "Text"}));
    private final SliderSetting font = add(FontManager.createFontSetting("Font"));
    private final SliderSetting effect = add(new SliderSetting(
            display, "Text Effect", 0, new String[] {"All Around", "Drop Shadow", "Depressed", "Raised", "None"}));
    private final ColorSetting edgeColor = add(new ColorSetting(display, "Character Edge Color", 0, 0, 0, 255));
    private final ButtonSetting background = add(new ButtonSetting(display, "Label Background", true));
    private final ColorSetting backgroundColor = add(new ColorSetting(display, "Label Background Color", 0, 0, 0, 140));
    private final SliderSetting backgroundRounding =
            add(new SliderSetting(display, "Label Background Rounding", 2, 0, 5, 0.5));
    private final GroupSetting filters = add(new GroupSetting("Item Filters"));
    private final ButtonSetting oresOnly = add(new ButtonSetting(filters, "Ores Only", false));
    private final ItemListSetting blacklist = add(new ItemListSetting(filters, "Blacklisted Items"));

    private final Map<Long, Group> byBlock = new HashMap<>();
    private final List<Group> pool = new ArrayList<>(), groups = new ArrayList<>();
    private final List<Group> labels = new ArrayList<>(), rows = new ArrayList<>();
    private final Map<Item, Map<Long, DropType>> types = new IdentityHashMap<>();
    private final BlockPos.Mutable block = new BlockPos.Mutable();
    private final double[] projected = new double[3];
    private RenderUtils.ProjectionContext projection;
    private Shader panel;
    private int separatorWidth;

    public ItemESP() {
        super("ItemESP", Module.category.render);
        liteModule = true;
        font.groupSetting = display;
        font.setSelectedOption("Minecraft");
        for (String id : new String[] {"stone_sword", "ladder", "arrow", "wool:*", "end_stone", "planks:*", "log2:*"}) {
            blacklist.addItem("minecraft:" + id);
        }
    }

    private <T extends Setting> T add(T setting) {
        registerSetting(setting);
        return setting;
    }

    @Override
    public void onDisable() {
        pool.clear();
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        pool.clear();
    }

    @Override
    public void guiUpdate() {
        boolean show = itemCount.isToggled();
        boolean edge = show && effect.getInput() != NO_EFFECT;
        boolean bg = show && background.isToggled();
        if (labelMode.visible != show || edgeColor.visible != edge || backgroundColor.visible != bg) {
            labelMode.visible = scale.visible = effect.visible = background.visible = font.visible = show;
            edgeColor.visible = edge;
            backgroundColor.visible = backgroundRounding.visible = bg;
            Setting.reloadModuleRows(this);
        }
    }

    public boolean hasVisibleOverlay() {
        return boxOpacity.getInput() > 0 || outline.isToggled() || itemCount.isToggled();
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderWorldLast(ForgeEvents.RenderWorldLastEvent event) {
        if (mc.world == null || mc.player == null || !hasVisibleOverlay()) return;
        boolean show = itemCount.isToggled(), names = show && labelMode.getInput() == 1;
        try {
            collect(event, show, names);
            if (groups.isEmpty()) return;
            if (groups.size() > 1) groups.sort(BY_HEIGHT);
            Window window = new Window(mc);
            projection = RenderUtils.captureProjectionContext(projection, window.getScale());
            EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
            boolean edges = outline.isToggled(), auto = autoScale.isToggled(), boxes = false;
            float alpha = (float) boxOpacity.getInput() / 100, maxScale = (float) scale.getInput();
            FeralFontRenderer renderer = show
                    ? FontManager.getRendererForPixelHeight(
                            FontManager.getSelectedFont(font), mc.textRenderer.fontHeight)
                    : null;
            int bg = show && background.isToggled() ? backgroundColor.getColor() : 0;
            separatorWidth = show && !names ? renderer.getStringWidth("-") : 0;
            for (Group g : groups) {
                if (!project(g, dispatcher, auto, alpha > 0 || edges)) continue;
                boxes |= g.box;
                if (show) addLabel(g, renderer, names, maxScale, auto, bg >>> 24 != 0);
            }
            if (boxes || !labels.isEmpty()) draw(window, renderer, boxes, edges, alpha, names, bg);
        } finally {
            byBlock.clear();
            groups.clear();
            labels.clear();
            rows.clear();
            types.clear();
        }
    }

    private void collect(ForgeEvents.RenderWorldLastEvent event, boolean show, boolean names) {
        Entity camera = mc.getCamera();
        Culler culler = RenderUtils.frustum;
        if (camera != null) culler.prepare(camera.x, camera.y, camera.z);
        float partial = event.partialTicks;
        boolean ores = oresOnly.isToggled();
        for (Entity entity : OverlayEntityScans.render(event, mc, Kind.ITEMS)) {
            if (!(entity instanceof ItemEntity) || entity.ticks < 3) continue;
            Box bounds = entity.getShape();
            if (!entity.ignoreCameraFrustum && (bounds == null || camera != null && !culler.isVisible(bounds)))
                continue;
            ItemStack stack = ((ItemEntity) entity).getItem();
            Item item = stack == null ? null : stack.getItem();
            if (item == null || stack.size <= 0) continue;
            int dye = isLeatherArmor(item) ? item.getColorTint(stack, 0) & 0xFFFFFF : 0;
            Long variant = ((long) stack.getMetadata() << 24) | dye;
            Map<Long, DropType> variants = types.computeIfAbsent(item, ignored -> new HashMap<>());
            DropType type = variants.get(variant);
            if (type == null) {
                type = new DropType(stack, dye, blacklist, ores);
                variants.put(variant, type);
            }
            if (type.color == 0) continue;
            if (names && (type.name == null || stack.hasCustomHoverName())) {
                type.name = StringUtils.stripFormatting(stack.getHoverName());
            }
            double x = RenderUtils.lerpX(entity, partial);
            double y = RenderUtils.lerpY(entity, partial);
            double z = RenderUtils.lerpZ(entity, partial);
            Long key = block.set(MathHelper.floor(x), MathHelper.floor(y), MathHelper.floor(z))
                    .toLong();
            Group group = byBlock.get(key);
            if (group == null) {
                int index = groups.size();
                group = index < pool.size() ? pool.get(index) : new Group();
                if (index == pool.size() && index < 256) pool.add(group);
                group.reset(x, y, z);
                byBlock.put(key, group);
                groups.add(group);
            }
            if (group.first == null || ITEM_ORDER.compare(type, group.first) < 0) group.first = type;
            if (show) group.add(type, stack.size);
        }
    }

    private static boolean isLeatherArmor(Item item) {
        return item instanceof ArmorItem && ((ArmorItem) item).getTier() == ArmorItem.Tier.CLOTH;
    }

    private boolean project(Group g, EntityRenderDispatcher camera, boolean autosize, boolean boxes) {
        double x = g.x - camera.cameraX, y = g.y - camera.cameraY, z = g.z - camera.cameraZ;
        double size = autosize ? 0.5 + 0.375 * (Math.max(6, Math.sqrt(x * x + y * y + z * z)) - 6) / 28 : 0.5;
        double half = size / 2;
        int visible = 0;
        for (int i = 0; i < 8; i++) {
            double cx = (i & 2) == 0 ? x - half : x + half, cz = (i & 1) == 0 ? z - half : z + half;
            if (!RenderUtils.projectTo2D(projection, cx, (i & 4) == 0 ? y : y + size, cz, projected)) continue;
            float px = (float) projected[0], py = (float) projected[1];
            if (!Float.isFinite(px) || !Float.isFinite(py) || !(projected[2] >= 0 && projected[2] < 1.0003684))
                continue;
            g.left = Math.min(g.left, px);
            g.right = Math.max(g.right, px);
            g.top = Math.min(g.top, py);
            g.bottom = Math.max(g.bottom, py);
            if (boxes) {
                g.corners[i * 2] = px;
                g.corners[i * 2 + 1] = py;
            }
            visible++;
        }
        boolean valid = visible >= 2 && g.left < g.right && g.top < g.bottom;
        g.box = boxes && visible == 8 && valid;
        return valid;
    }

    private void addLabel(Group g, FeralFontRenderer font, boolean names, float scale, boolean auto, boolean bg) {
        measure(g, font, names, scale, auto, bg);
        if (names) {
            // Descending screen bottom: as a label moves up it can only encounter later rows.
            int i = 0;
            for (; i < rows.size(); i++) {
                Group row = rows.get(i);
                if (row.labelY + row.height <= g.labelY) break;
                if (g.overlaps(row) && g.near(row)) g.labelY = row.labelY - g.height - (bg ? 1 : 2);
            }
            while (i > 0 && rows.get(i - 1).labelY + rows.get(i - 1).height < g.labelY + g.height) i--;
            rows.add(i, g);
            if (g.labelY + g.height < 0) return;
        } else {
            for (int i = 0; i < labels.size(); ) {
                Group other = labels.get(i);
                if (g.overlaps(other) && g.near(other)) {
                    g.merge(labels.remove(i));
                    measure(g, font, false, scale, auto, bg);
                    i = 0;
                } else i++;
            }
        }
        labels.add(g);
    }

    private void measure(Group g, FeralFontRenderer font, boolean names, float scale, boolean auto, boolean bg) {
        int width = names ? 0 : (g.size - 1) * separatorWidth;
        for (int i = 0; i < g.size; i++) {
            Part part = g.parts.get(i);
            part.measure(font, names);
            width = names ? Math.max(width, part.width) : width + part.width;
        }
        float s = auto ? Math.max(.2F, scale * Math.min(1, (g.bottom - g.top) / (font.getFontHeight() * 1.5F))) : scale;
        int height = names
                ? font.getTextBottomOffset() - font.getTextTopOffset() + (g.size - 1) * font.getLineHeight()
                : font.getFontHeight();
        g.textScale = s;
        g.textWidth = width;
        // Stack full name panels. Number merging must stay independent of the background setting.
        g.width = (width + (names && bg ? 5 : 0)) * s;
        g.height = (height + (names && bg ? 3 : 0)) * s;
        g.labelX = (g.left + g.right - g.width) / 2;
        g.labelY = names ? g.top - g.height - 2 : (g.top + g.bottom - g.height) / 2;
    }

    private void draw(
            Window window, FeralFontRenderer font, boolean boxes, boolean edges, float alpha, boolean names, int bg) {
        int matrix = GL11.glGetInteger(GL11.GL_MATRIX_MODE);
        int active = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GlStateManager.activeTexture(GLX.GL_TEXTURE0);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, window.getScaledWidth(), window.getScaledHeight(), 0, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT
                | GL11.GL_COLOR_BUFFER_BIT
                | GL11.GL_DEPTH_BUFFER_BIT
                | GL11.GL_LINE_BIT
                | GL11.GL_CURRENT_BIT
                | GL11.GL_TEXTURE_BIT);
        try {
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_FOG);
            GL11.glDisable(GL11.GL_LIGHTING);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GLX.blendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ZERO);
            GLX.activeTexture(GLX.GL_TEXTURE1);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GLX.activeTexture(GLX.GL_TEXTURE0);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            if (boxes && alpha > 0) drawBoxes(GL11.GL_QUADS, FACES, alpha);
            if (boxes && edges) {
                GL11.glLineWidth(1.5F);
                drawBoxes(GL11.GL_LINES, EDGES, 1);
            }
            if (labels.isEmpty()) return;
            if (bg >>> 24 != 0) drawBackgrounds(bg, names);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GlStateManager.clearColor();
            drawLabels(font, names, names && bg >>> 24 != 0);
        } finally {
            GL11.glPopAttrib();
            if (!labels.isEmpty()) restoreFontState(font);
            GlStateManager.activeTexture(active);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(matrix);
        }
    }

    private void drawBackgrounds(int bg, boolean names) {
        float rounding = (float) backgroundRounding.getInput();
        if (rounding > 0 && panel == null && GLContext.getCapabilities().OpenGL20) {
            // Local coordinates and half extents in units of the corner radius, one quad per label.
            panel = new Shader("#version 120\nuniform vec4 tint;\nvoid main() {\n"
                    + "  vec4 p = gl_TexCoord[0];\n"
                    + "  vec2 q = abs(p.xy) - p.zw + 1.0;\n"
                    + "  float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - 1.0;\n"
                    + "  gl_FragColor = vec4(tint.rgb, tint.a * clamp(0.5 - d / fwidth(p.x), 0.0, 1.0));\n}");
            if (panel.program > 0 && GL20.glGetProgrami(panel.program, GL20.GL_LINK_STATUS) == 0) {
                GL20.glDeleteProgram(panel.program);
                panel.program = -1;
            }
        }
        boolean smooth = rounding > 0 && panel != null && panel.program > 0;
        int previous = smooth ? GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM) : 0;
        try {
            if (smooth) {
                panel.use();
                panel.uniformf(
                        "tint", (bg >> 16 & 255) / 255f, (bg >> 8 & 255) / 255f, (bg & 255) / 255f, (bg >>> 24) / 255f);
            } else RenderUtils.glColor(bg, (bg >>> 24) / 255f);
            GL11.glBegin(GL11.GL_QUADS);
            for (Group g : labels) {
                float pad = names ? 0 : g.textScale;
                float x = g.labelX - 2.5f * pad, y = g.labelY - pad, w = g.width + 5 * pad, h = g.height + 2 * pad;
                float r = Math.min(rounding * g.textScale, Math.min(w, h) / 2);
                if (!smooth) {
                    roundedStrip(x, y, x + w, y + h, r);
                    continue;
                }
                float a = w / (2 * r), b = h / (2 * r), u = a + .5f / r, v = b + .5f / r;
                panelCorner(x - .5f, y - .5f, -u, -v, a, b);
                panelCorner(x - .5f, y + h + .5f, -u, v, a, b);
                panelCorner(x + w + .5f, y + h + .5f, u, v, a, b);
                panelCorner(x + w + .5f, y - .5f, u, -v, a, b);
            }
            GL11.glEnd();
        } finally {
            if (smooth) GL20.glUseProgram(previous);
        }
    }

    private static void panelCorner(float x, float y, float u, float v, float a, float b) {
        GL11.glTexCoord4f(u, v, a, b);
        GL11.glVertex2f(x, y);
    }

    private static void roundedStrip(float left, float top, float right, float bottom, float r) {
        float x = left, inset = r;
        int steps = r == 0 ? 0 : 3;
        for (int i = 4 - steps; i <= 4 + steps; i++) {
            int angle = 10 * Math.min(i, 7 - i);
            float dx = r * (1 - (float) RenderUtils.COS_0_90[angle]);
            float dy = r * (1 - (float) RenderUtils.SIN_0_90[angle]);
            float next = i <= 3 ? left + dx : right - dx;
            GL11.glVertex2f(x, top + inset);
            GL11.glVertex2f(x, bottom - inset);
            GL11.glVertex2f(next, bottom - dy);
            GL11.glVertex2f(next, top + dy);
            x = next;
            inset = dy;
        }
    }

    private void drawBoxes(int primitive, int[] vertices, float alpha) {
        GL11.glBegin(primitive);
        for (Group g : groups) {
            if (!g.box) continue;
            RenderUtils.glColor(g.first.color, alpha);
            for (int i : vertices) GL11.glVertex2f(g.corners[i * 2], g.corners[i * 2 + 1]);
        }
        GL11.glEnd();
    }

    // glPopAttrib restores the driver. Match the caches touched by the selected font.
    private static void restoreFontState(FeralFontRenderer font) {
        GlStateManager.clearColor();
        GlStateManager.bindTexture(GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D));
        if (GL11.glIsEnabled(GL11.GL_ALPHA_TEST)) GlStateManager.enableAlphaTest();
        else GlStateManager.disableAlphaTest();
        if (!(font instanceof MinecraftFontAdapter)) {
            if (GL11.glIsEnabled(GL11.GL_TEXTURE_2D)) GlStateManager.enableTexture();
            else GlStateManager.disableTexture();
            if (GL11.glIsEnabled(GL11.GL_BLEND)) GlStateManager.enableBlend();
            else GlStateManager.disableBlend();
            GlStateManager.blendFuncSeparate(
                    GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB), GL11.glGetInteger(GL14.GL_BLEND_DST_RGB),
                    GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA), GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA));
        }
    }

    private void drawLabels(FeralFontRenderer font, boolean names, boolean bg) {
        boolean vanilla = font instanceof MinecraftFontAdapter;
        boolean batch = vanilla
                && !names
                && !mc.textRenderer.getUnicode()
                && !mc.textRenderer.isBidirectional()
                && ((MinecraftFontAdapter) font).getScale() == 1;
        int style = (int) effect.getInput();
        int edge = style == NO_EFFECT ? 0 : edgeColor.getColor();
        if (edge >>> 24 == 0) style = NO_EFFECT;
        else if (edge >>> 24 < 255) {
            GL11.glAlphaFunc(GL11.GL_GREATER, 0);
            if (vanilla) edge = RenderUtils.withAlpha(edge, Math.max(4, edge >>> 24));
        }
        float[] offsets = OFFSETS[style];
        float left = (bg ? 2.5f : 0) + (vanilla ? .5f : 0);
        float top = (bg ? 1.5f : 0) + (vanilla && !names ? 1 : 0) - font.getTextTopOffset();
        if (batch) {
            mc.getTextureManager().bind(ASCII);
            GL11.glBegin(GL11.GL_QUADS);
        }
        try {
            for (Group g : labels) {
                if (!batch) {
                    GL11.glLoadIdentity();
                    GL11.glTranslatef(g.labelX, g.labelY, 0);
                    GL11.glScalef(g.textScale, g.textScale, 1);
                }
                for (int pass = 0; pass < offsets.length; pass += 2) {
                    boolean face = pass == offsets.length - 2;
                    float x = left + offsets[pass], y = top + offsets[pass + 1];
                    for (int i = 0; i < g.size; i++) {
                        Part p = g.parts.get(i);
                        if (!names && i > 0) {
                            write(batch ? null : font, g, "-", x, y, face ? WHITE : edge);
                            x += separatorWidth;
                        }
                        float px = names ? x + (g.textWidth - p.width) * .5f : x;
                        write(batch ? null : font, g, face ? p.text : p.plain, px, y, face ? p.type.color : edge);
                        if (names) y += font.getLineHeight();
                        else x += p.width;
                    }
                }
            }
        } finally {
            if (batch) GL11.glEnd();
        }
    }

    private static void write(FeralFontRenderer font, Group g, String text, float x, float y, int rgb) {
        if (font != null) {
            font.drawString(text, x, y, rgb);
            return;
        }
        // Only digits and '-' use this batch. Match drawBasicGlyph's atlas insets and pack widths.
        RenderUtils.glColor(rgb, (rgb >>> 24) / 255f);
        float s = g.textScale, top = g.labelY + y * s, bottom = top + 7.99f * s;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            int advance = mc.textRenderer.getWidth(c);
            float u = (c % 16) * 8, v = (c / 16) * 8, w = advance - 1.01f;
            float left = g.labelX + x * s, right = left + w * s;
            glyphCorner(left, top, u, v);
            glyphCorner(left, bottom, u, v + 7.99f);
            glyphCorner(right, bottom, u + w, v + 7.99f);
            glyphCorner(right, top, u + w, v);
            x += advance;
        }
    }

    private static void glyphCorner(float x, float y, float u, float v) {
        GL11.glTexCoord2f(u / 128, v / 128);
        GL11.glVertex2f(x, y);
    }

    private static final class Group {
        private double x, y, z;
        private final List<Part> parts = new ArrayList<>(1);
        private final float[] corners = new float[16];
        private int size, textWidth;
        private DropType first;
        private boolean box;
        private float left, right, top, bottom;
        private float textScale, labelX, labelY, width, height;

        private void reset(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
            left = top = Float.POSITIVE_INFINITY;
            right = bottom = Float.NEGATIVE_INFINITY;
            first = null;
            size = 0;
        }

        private void add(DropType type, int count) {
            int i = 0;
            while (i < size && ITEM_ORDER.compare(parts.get(i).type, type) < 0) i++;
            if (i < size && ITEM_ORDER.compare(parts.get(i).type, type) == 0) {
                parts.get(i).count += count;
                return;
            }
            if (size == parts.size()) parts.add(new Part());
            Part part = parts.get(size);
            for (int j = size++; j > i; j--) parts.set(j, parts.get(j - 1));
            parts.set(i, part);
            part.type = type;
            part.count = count;
        }

        private void merge(Group other) {
            for (int i = 0; i < other.size; i++) {
                Part part = other.parts.get(i);
                add(part.type, part.count);
            }
            x = (x + other.x) / 2;
            y = (y + other.y) / 2;
            z = (z + other.z) / 2;
            left = Math.min(left, other.left);
            right = Math.max(right, other.right);
            top = Math.min(top, other.top);
            bottom = Math.max(bottom, other.bottom);
        }

        private boolean near(Group other) {
            double dx = x - other.x, dy = y - other.y, dz = z - other.z;
            return dx * dx + dy * dy + dz * dz <= 2.25;
        }

        private boolean overlaps(Group other) {
            return labelX < other.labelX + other.width
                    && labelX + width > other.labelX
                    && labelY < other.labelY + other.height
                    && labelY + height > other.labelY;
        }
    }

    private static final class Part {
        private DropType type;
        private int count, lastCount, width;
        private String name, text, plain;

        private void measure(FeralFontRenderer font, boolean names) {
            String next = names ? type.displayName() : "";
            if (lastCount != count || !next.equals(name)) {
                name = next;
                lastCount = count;
                text = names ? count + "x " + name : Integer.toString(count);
                plain = text.indexOf('\u00a7') < 0 ? text : StringUtils.stripFormatting(text);
            }
            width = font.getStringWidth(text);
        }
    }

    private static final class DropType {
        private final String id, key;
        private final int oreOrder, dye, color;
        private String name;

        private DropType(ItemStack stack, int dye, ItemListSetting blacklist, boolean oresOnly) {
            Identifier registry = (Identifier) Item.REGISTRY.getKey(stack.getItem());
            id = registry == null ? "" : registry.getPath();
            int meta = stack.getMetadata();
            String base = registry == null || "minecraft".equals(registry.getNamespace()) ? id : registry.toString();
            key = meta == 0 ? base : base + ':' + meta;
            oreOrder = oreOrder(id);
            this.dye = dye;
            boolean skip =
                    registry == null || oresOnly && oreOrder >= RESOURCE_COLORS.length || blacklist.matches(stack);
            color = skip ? 0 : itemColor(stack);
        }

        private String displayName() {
            if ("tnt".equals(id)) return "T\u00a7fN\u00a7cT";
            return name == null || name.isEmpty() ? id.replace('_', ' ') : name;
        }

        private static int oreOrder(String id) {
            if (id.equals("emerald") || id.equals("emerald_block") || id.equals("emerald_ore")) return 0;
            if (id.equals("diamond") || id.equals("diamond_block") || id.equals("diamond_ore")) return 1;
            if (id.equals("gold_ingot") || id.equals("gold_block") || id.equals("gold_ore")) return 2;
            if (id.equals("iron_ingot") || id.equals("iron_block") || id.equals("iron_ore")) return 3;
            return RESOURCE_COLORS.length;
        }

        private int itemColor(ItemStack stack) {
            if (oreOrder < RESOURCE_COLORS.length) return RESOURCE_COLORS[oreOrder];
            Item item = stack.getItem();
            if (item instanceof PotionItem || item instanceof SpawnEggItem)
                return 0xFF000000 | item.getColorTint(stack, 0);
            if (isLeatherArmor(item)) return 0xFF000000 | dye;
            if (id.equals("tnt") || id.equals("tnt_minecart")) return 0xFFFF5555;
            if (id.equals("chest") || id.equals("trapped_chest")) return 0xFFAA793E;
            if (id.equals("ender_chest")) return 0xFF397772;
            ItemModelShaper shaper = mc.getItemRenderer().getModelShaper();
            BakedModel model = shaper.getModel(stack);
            TextureAtlasSprite sprite = model == shaper.getManager().getMissingModel() ? null : model.getParticleIcon();
            if (sprite != null && sprite != shaper.getManager().getBlocksAtlas().getMissingSprite()) {
                int color = TEXTURE_COLORS.computeIfAbsent(sprite, DropType::spriteColor);
                if (color != 0) return color;
            }
            int hue = (key.hashCode() & Integer.MAX_VALUE) % 360;
            return Color.HSBtoRGB(hue / 360.0F, 0.62F, 1);
        }

        private static int spriteColor(TextureAtlasSprite sprite) {
            for (int i = 0; i < sprite.getFrameCount(); i++) {
                int[][] frame = sprite.getFrame(i);
                if (frame != null && frame.length > 0 && frame[0] != null) return textureColor(frame[0]);
            }
            // Vanilla clears static frames after baking. Read the active pack's original image once.
            Identifier name = new Identifier(sprite.getName());
            Identifier path = new Identifier(name.getNamespace(), "textures/" + name.getPath() + ".png");
            try {
                Resource resource = mc.getResourceManager().getResource(path);
                try (InputStream stream = resource.asStream()) {
                    resource.getMetadata("animation"); // Consumes/closes the optional sidecar stream.
                    BufferedImage image = ImageIO.read(stream);
                    if (image != null) {
                        int width = image.getWidth(), height = image.getHeight();
                        return textureColor(image.getRGB(0, 0, width, height, null, 0, width));
                    }
                }
            } catch (IOException | JsonParseException | IllegalStateException ignored) {
                // A missing or unreadable sprite still has a stable fallback.
            }
            return 0;
        }

        private static int textureColor(int[] pixels) {
            long red = 0, green = 0, blue = 0, weight = 0;
            for (int pixel : pixels) {
                int alpha = pixel >>> 24;
                red += (pixel >> 16 & 255) * alpha;
                green += (pixel >> 8 & 255) * alpha;
                blue += (pixel & 255) * alpha;
                weight += alpha;
            }
            return weight == 0
                    ? 0
                    : 0xFF000000 | (int) (red / weight) << 16 | (int) (green / weight) << 8 | (int) (blue / weight);
        }
    }
}
