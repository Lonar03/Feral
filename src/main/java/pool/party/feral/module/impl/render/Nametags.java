package pool.party.feral.module.impl.render;

import java.nio.Buffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.entity.EntityRenderDispatcher;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.client.render.vertex.BufferBuilder;
import net.minecraft.client.render.vertex.DefaultVertexFormat;
import net.minecraft.client.render.vertex.Tesselator;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.ArmorStandEntity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.mob.monster.boss.WitherEntity;
import net.minecraft.entity.living.mob.passive.VillagerEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.BowItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.SwordItem;
import net.minecraft.item.ToolItem;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import pool.party.feral.mixin.impl.accessor.IAccessorEntityRenderer;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.client.Settings;
import pool.party.feral.module.impl.world.AntiBot;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.OverlayEntityScans;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.RenderUtils.DepthLayer;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.WorldEntityScan.Kind;
import pool.party.feral.utility.font.FeralFontRenderer;
import pool.party.feral.utility.font.FontManager;

public class Nametags extends Module {
    private static final float AUTO_SCALE_THRESHOLD = 5.0F;
    private static final Comparator<Nametags.NametagRenderState> FAR_TO_NEAR =
            (a, b) -> Double.compare(b.distanceSq, a.distanceSq);
    private static final int ITEM_SPACING = 14;
    private static final int[] EQUIPMENT_ORDER = {0, 4, 3, 2, 1}; // Hand, then armor from head to feet.
    private static final int ENCHANT_LINE_HEIGHT = 8;
    private static final int ENCHANT_Y_OFFSET = 24;
    private SliderSetting scale;
    private SliderSetting font;
    private ButtonSetting autoScale;
    private ButtonSetting onlyRenderName;
    private SliderSetting background;
    private final ButtonSetting seeThrough = new ButtonSetting("See through", false);
    private final SliderSetting opacity = new SliderSetting("Opacity", "%", 40, 0, 100, 1).scrollable();
    private ButtonSetting bgBorder;
    private ButtonSetting showHealth;
    private ButtonSetting textShadow;
    private ButtonSetting showDistance;
    private ButtonSetting showInvis;
    private ButtonSetting showArmor;
    private ButtonSetting showEnchants;
    private ButtonSetting showStackSize;
    private ButtonSetting showDurability;
    private ButtonSetting renderSelf;
    private ButtonSetting showMobs;
    private ButtonSetting hideVanilla;
    private ColorSetting friendColor;
    private ColorSetting enemyColor;
    private final List<Nametags.NametagRenderState> renderStates = new ArrayList<>();
    private final FloatBuffer frontCameraModelView = BufferUtils.createFloatBuffer(16);
    private final FloatBuffer frontNametagRotation = BufferUtils.createFloatBuffer(16);
    private int renderStateCount = 0;
    private static final int[] ARMOR_ENCHANT_IDS = new int[] {0, 7, 34};
    private static final String[] ARMOR_ENCHANT_ABBR = new String[] {"P", "T", "U"};
    private static final int[] SWORD_ENCHANT_IDS = new int[] {16, 20, 19};
    private static final String[] SWORD_ENCHANT_ABBR = new String[] {"S", "F", "K"};
    private static final int[] BOW_ENCHANT_IDS = new int[] {48, 49, 50};
    private static final String[] BOW_ENCHANT_ABBR = new String[] {"Pw", "Pu", "Fl"};
    private static final int[] TOOL_ENCHANT_IDS = new int[] {32, 35, 34};
    private static final String[] TOOL_ENCHANT_ABBR = new String[] {"E", "Fo", "U"};
    private static final int[] MISC_ENCHANT_IDS = new int[] {19};
    private static final String[] MISC_ENCHANT_ABBR = new String[] {"K"};

    public Nametags() {
        super("Nametags", Module.category.render, 0);
        this.liteModule = true;
        this.registerSetting(this.background = new SliderSetting("Background", true, 0.5, 0.0, 1.0, 0.05));
        this.registerSetting(this.scale = new SliderSetting("Scale", 1.0, 0.1, 2.0, 0.1));
        this.registerSetting(this.font = FontManager.createFontSetting("Font"));
        this.registerSetting(this.autoScale = new ButtonSetting("Auto-scale", false));
        this.registerSetting(this.seeThrough);
        this.registerSetting(this.opacity);
        this.registerSetting(this.onlyRenderName = new ButtonSetting("Only render name", false));
        this.registerSetting(this.renderSelf = new ButtonSetting("Render self", false));
        this.registerSetting(this.showMobs = new ButtonSetting("Show mobs", false));
        this.registerSetting(this.bgBorder = new ButtonSetting("Background border", false));
        this.registerSetting(this.showHealth = new ButtonSetting("Show health", false));
        this.registerSetting(this.textShadow = new ButtonSetting("Text shadow", false));
        this.registerSetting(this.hideVanilla = new ButtonSetting("Hide vanilla", true));
        this.registerSetting(this.showDistance = new ButtonSetting("Show distance", false));
        this.registerSetting(this.showInvis = new ButtonSetting("Show invis", true));
        this.registerSetting(this.friendColor = new ColorSetting("Friend color", 85, 255, 255));
        this.registerSetting(this.enemyColor = new ColorSetting("Enemy color", 255, 85, 85));
        this.registerSetting(new DescriptionSetting("Armor settings"));
        this.registerSetting(this.showArmor = new ButtonSetting("Show armor", false));
        this.registerSetting(this.showEnchants = new ButtonSetting("Show enchants", false));
        this.registerSetting(this.showDurability = new ButtonSetting("Show durability", false));
        this.registerSetting(this.showStackSize = new ButtonSetting("Show stack size", false));
        this.guiUpdate();
    }

    @Override
    public void guiUpdate() {
        this.opacity.setVisible(this.seeThrough.isToggled(), this);
    }

    @Override
    public void onDisable() {
        this.setRenderStateCount(0);
        DepthLayer.release();
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldUnload(ForgeEvents.WorldEvent.Unload event) {
        this.setRenderStateCount(0);
    }

    @ForgeEvents.SubscribeEvent
    public void onClientTick(ForgeEvents.TickEvent.ClientTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            if (Utils.nullCheck() && mc.world != null) {
                this.updateRenderStates(event);
            } else {
                this.setRenderStateCount(0);
            }
        }
    }

    // GUI overlays can clear world depth. Only move the depth-aware pass ahead of them.
    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onRenderWithDepth(ForgeEvents.RenderWorldLastEvent event) {
        if (this.seeThrough.isToggled() && this.opacity.getInput() < 100 && Utils.nullCheck())
            this.renderNametags(event.partialTicks, (float) (this.opacity.getInput() / 100));
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.LOWEST)
    public void onRenderWorldLast(ForgeEvents.RenderWorldLastEvent event) {
        if ((!this.seeThrough.isToggled() || this.opacity.getInput() >= 100) && Utils.nullCheck())
            this.renderNametags(event.partialTicks, 1);
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderLiving(ForgeEvents.RenderLivingEvent.Specials.Pre event) {
        if (this.hideVanilla.isToggled()) {
            if (event.entity instanceof LivingEntity) {
                LivingEntity player = (LivingEntity) event.entity;
                if (this.shouldRenderNametag(player)) {
                    event.setCanceled(true);
                }
            }
        }
    }

    public boolean showsMobs() {
        return this.showMobs.isToggled();
    }

    private void updateRenderStates(ForgeEvents.TickEvent.ClientTickEvent event) {
        Entity viewer = mc.getCamera();
        if (viewer == null) {
            this.setRenderStateCount(0);
        } else {
            FeralFontRenderer fontRenderer = null;
            boolean renderDistance = this.showDistance.isToggled();
            boolean renderArmor = this.showArmor.isToggled();
            float baseScale = this.computeBaseScaleValue();
            int count = 0;

            // Show mobs: every living entity instead of only players
            List<? extends Entity> candidates =
                    this.showsMobs() ? OverlayEntityScans.tick(event, mc, Kind.LIVING) : mc.world.players;
            for (Entity candidate : candidates) {
                if (candidate instanceof LivingEntity && this.shouldRenderNametag((LivingEntity) candidate)) {
                    LivingEntity player = (LivingEntity) candidate;
                    double dx = player.x - viewer.x;
                    double dy = player.y - viewer.y;
                    double dz = player.z - viewer.z;
                    double distanceSq = dx * dx + dy * dy + dz * dz;
                    if (count == this.renderStates.size()) this.renderStates.add(new NametagRenderState());
                    NametagRenderState state = this.renderStates.get(count++);
                    state.player = player;
                    state.distanceSq = distanceSq;
                    state.displayName = this.buildDisplayName(
                            player, renderDistance, renderDistance ? (float) Math.sqrt(distanceSq) : 0.0F);
                    if (fontRenderer == null) fontRenderer = this.getNametagFontRenderer();
                    state.stringHalfWidth = fontRenderer.getStringWidth(state.displayName) / 2;
                    state.relationshipColor = this.resolveRelationshipColor(player);
                    state.teamColor = this.bgBorder.isToggled() && state.relationshipColor == -1
                            ? Utils.getColorFromEntity(player)
                            : -1;
                    state.baseScale = baseScale;
                    state.yOffset = (player.isSneaking() ? player.height - 0.3F : player.height) + 0.3F;
                    state.updateItems(renderArmor);
                }
            }

            this.setRenderStateCount(count);
            if (count > 1) {
                if (count == this.renderStates.size()) this.renderStates.sort(FAR_TO_NEAR);
                else this.renderStates.subList(0, count).sort(FAR_TO_NEAR);
            }
        }
    }

    private void setRenderStateCount(int count) {
        for (int i = count; i < this.renderStateCount; i++) {
            NametagRenderState state = this.renderStates.get(i);
            state.player = null;
            state.displayName = null;
            state.updateItems(false);
        }
        this.renderStateCount = count;
    }

    private void renderNametags(float partialTicks, float hiddenOpacity) {
        if (this.renderStateCount == 0) return;
        EntityRenderDispatcher renderManager = mc.getEntityRenderDispatcher();
        TextRenderer itemFontRenderer = mc.textRenderer;
        if (renderManager != null && itemFontRenderer != null) {
            FeralFontRenderer textRenderer = this.getNametagFontRenderer();
            ((IAccessorEntityRenderer) mc.gameRenderer).callSetupCameraTransform(partialTicks, 0);
            boolean frontView = mc.options.perspective == 2;
            if (frontView) {
                this.updateFrontNametagRotation();
            }
            boolean layered = hiddenOpacity < 1 && DepthLayer.prepare(hiddenOpacity);

            try {
                for (int i = 0; i < this.renderStateCount; i++) {
                    NametagRenderState state = this.renderStates.get(i);
                    if (state.player != null && RenderUtils.isInViewFrustum(state.player)) {
                        this.renderCustomName(
                                state, partialTicks, renderManager, textRenderer, itemFontRenderer, frontView, layered);
                    }
                }
            } finally {
                if (layered) DepthLayer.finish();
                GlStateManager.enableDepthTest();
                GlStateManager.depthMask(true);
                GlStateManager.disableLighting();
                GlStateManager.disableRescaleNormal();
                GlStateManager.disableBlend();
                GlStateManager.enableAlphaTest();
                GlStateManager.enableTexture();
                GlStateManager.blendFuncSeparate(770, 771, 1, 0);
                GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
            }
        }
    }

    private boolean shouldRenderNametag(LivingEntity player) {
        if (player == null) {
            return false;
        }

        if (player != mc.player) {
            if (player.removed || player.deathTicks > 0) {
                return false;
            } else if (!this.showInvis.isToggled() && player.isInvisible()) {
                return false;
            } else if (player instanceof PlayerEntity) {
                return !AntiBot.isBot(player);
            } else {
                return this.showMobs.isToggled() && !(player instanceof ArmorStandEntity) && !isFakeMob(player);
            }
        } else {
            return this.renderSelf.isToggled() && mc.options.perspective != 0;
        }
    }

    /**
     * Hypixel uses invisible villagers as Zombies window hitboxes and invisible withers to draw boss bars, so they
     * aren't real mobs even with "Show invis" on.
     */
    private static boolean isFakeMob(LivingEntity entity) {
        return entity.isInvisible() && (entity instanceof VillagerEntity || entity instanceof WitherEntity);
    }

    private String buildDisplayName(LivingEntity entity, boolean showDist, float distance) {
        String name;
        if (this.onlyRenderName.isToggled()) {
            String formatted = Utils.getFirstColorCode(entity.getDisplayName().getFormattedString());
            String color = formatted.length() >= 2 && formatted.charAt(0) == 167 ? formatted : "";
            name = color + entity.getName();
        } else {
            name = entity.getDisplayName().getFormattedString();
        }

        if (entity instanceof PlayerEntity && ModuleManager.murderMystery != null) {
            name += ModuleManager.murderMystery.getNameIcon(entity.getUuid());
        }

        if (this.showHealth.isToggled()) {
            name = this.appendHealth(name, entity);
        }

        if (showDist) {
            int dist = (int) distance;
            String distColor = dist <= 8 ? "§c" : (dist <= 15 ? "§6" : (dist <= 25 ? "§e" : "§7"));
            name = distColor + dist + "m§r " + name;
        }

        return name;
    }

    private int resolveRelationshipColor(LivingEntity entity) {
        if (!(entity instanceof PlayerEntity)) {
            return -1;
        } else if (Utils.isFriended((PlayerEntity) entity)) {
            return this.friendColor.getColor();
        } else {
            return Utils.isEnemy((PlayerEntity) entity) ? this.enemyColor.getColor() : -1;
        }
    }

    private float computeBaseScaleValue() {
        return (float) this.scale.getInput() * 0.02F;
    }

    private float computeScaleValue(float distance) {
        float scaleValue = this.computeBaseScaleValue();

        float effectiveDistance = Math.max(1.0F, distance);
        float scaledValue = scaleValue * (effectiveDistance / 5.0F);
        return Math.max(scaleValue, scaledValue);
    }

    private void updateFrontNametagRotation() {
        ((Buffer) this.frontCameraModelView).clear();
        GL11.glGetFloat(2982, this.frontCameraModelView);
        ((Buffer) this.frontNametagRotation).clear();

        for (int row = 0; row < 3; row++) {
            float sign = row == 1 ? 1.0F : -1.0F;
            this.frontNametagRotation.put(sign * this.frontCameraModelView.get(row));
            this.frontNametagRotation.put(sign * this.frontCameraModelView.get(row + 4));
            this.frontNametagRotation.put(sign * this.frontCameraModelView.get(row + 8));
            this.frontNametagRotation.put(0.0F);
        }

        this.frontNametagRotation.put(0.0F).put(0.0F).put(0.0F).put(1.0F);
        ((Buffer) this.frontNametagRotation).flip();
    }

    private void renderCustomName(
            Nametags.NametagRenderState state,
            float partialTicks,
            EntityRenderDispatcher renderManager,
            FeralFontRenderer textRenderer,
            TextRenderer itemFontRenderer,
            boolean frontView,
            boolean layered) {
        LivingEntity entity = state.player;
        if (entity != null && !entity.removed && entity.deathTicks <= 0) {
            double x = RenderUtils.lerpX(entity, partialTicks) - renderManager.cameraX;
            double y = RenderUtils.lerpY(entity, partialTicks) - renderManager.cameraY;
            double z = RenderUtils.lerpZ(entity, partialTicks) - renderManager.cameraZ;
            float renderScale = state.baseScale;
            if (this.autoScale.isToggled()) {
                renderScale = this.computeScaleValue((float) Math.sqrt(x * x + y * y + z * z));
            }

            GlStateManager.pushMatrix();
            GlStateManager.translatef((float) x, (float) y + state.yOffset, (float) z);
            if (frontView) {
                GL11.glMultMatrix(this.frontNametagRotation);
            } else {
                GlStateManager.rotatef(-renderManager.cameraYaw, 0.0F, 1.0F, 0.0F);
                GlStateManager.rotatef(renderManager.cameraPitch, 1.0F, 0.0F, 0.0F);
            }

            GlStateManager.scalef(-renderScale, -renderScale, renderScale);
            GlStateManager.translatef(0.0F, -10.0F, 0.0F);
            try {
                if (layered
                        && !DepthLayer.beginTag(
                                Math.max(state.stringHalfWidth, state.totalItems * ITEM_SPACING / 2) + 6,
                                state.totalItems == 0 ? -8 : -32,
                                (int) textRenderer.getTextBottomOffset() + 6)) {
                    return;
                }
                RenderUtils.prepareWorldTextState();
                if (this.background.getInput() > 0.01 || this.bgBorder.isToggled() || state.relationshipColor != -1) {
                    this.renderBackground(
                            state.stringHalfWidth, 0.0F, state.teamColor, state.relationshipColor, textRenderer);
                }
                this.drawDisplayName(state, textRenderer);
                if (state.totalItems > 0) {
                    RenderUtils.prepareWorldTextState();
                    if (!layered) RenderUtils.captureItemProjection();
                }
                int iconX = -(state.totalItems * ITEM_SPACING) / 2;
                for (int i = 0; i < state.totalItems; i++) {
                    this.renderItemStack(state.items[i], iconX, -20, itemFontRenderer);
                    iconX += ITEM_SPACING;
                }
            } finally {
                GlStateManager.popMatrix();
            }
        }
    }

    private void drawDisplayName(Nametags.NametagRenderState state, FeralFontRenderer textRenderer) {
        textRenderer.drawString(state.displayName, -state.stringHalfWidth, 0.0F, -1, this.textShadow.isToggled());
    }

    private void renderBackground(
            int stringWidth, float textY, int teamColor, int relationshipColor, FeralFontRenderer fontRenderer) {
        GlStateManager.disableTexture();
        Tesselator tessellator = Tesselator.getInstance();
        BufferBuilder worldRenderer = tessellator.getBuffer();
        float alpha = (float) this.background.getInput();
        float innerLeft = -stringWidth - 3.0F;
        float innerRight = stringWidth + 3.0F;
        float innerTop = textY + fontRenderer.getTextTopOffset() - 3.0F;
        float innerBottom = textY + fontRenderer.getTextBottomOffset() + 2.0F;
        worldRenderer.begin(7, DefaultVertexFormat.POSITION_COLOR);
        int opacity = (int) (alpha * 255);
        if (alpha > 0.01F)
            RenderUtils.colorRect(worldRenderer, innerLeft, innerTop, innerRight, innerBottom, 0, opacity << 24);
        if (this.bgBorder.isToggled() || relationshipColor != -1) {
            int rgb = relationshipColor != -1 ? relationshipColor : teamColor == -1 ? 0x999999 : teamColor;
            int color = (rgb & 0xFFFFFF) | (relationshipColor != -1 ? opacity : 255) << 24;
            float left = innerLeft - 1, right = innerRight + 1, top = innerTop - 1, bottom = innerBottom + 1;
            float z = -0.001F;
            RenderUtils.colorRect(worldRenderer, left, top, right, innerTop, z, color);
            RenderUtils.colorRect(worldRenderer, left, innerBottom, right, bottom, z, color);
            RenderUtils.colorRect(worldRenderer, left, innerTop, innerLeft, innerBottom, z, color);
            RenderUtils.colorRect(worldRenderer, innerRight, innerTop, right, innerBottom, z, color);
        }
        tessellator.end();
        GlStateManager.enableTexture();
    }

    private FeralFontRenderer getNametagFontRenderer() {
        return FontManager.getNametagRenderer(FontManager.getSelectedFont(this.font));
    }

    private String appendHealth(String name, LivingEntity entity) {
        float health = Math.max(0.0F, entity.getHealth());
        float maxHealth = entity.getMaxHealth();
        if (maxHealth <= 0.0F) {
            maxHealth = 20.0F;
        }

        boolean heartsMode = Settings.showHealthAsHearts.isToggled();
        double ratio = health / maxHealth;
        String color = ratio < 0.3 ? "§c" : (ratio < 0.5 ? "§6" : (ratio < 0.7 ? "§e" : "§a"));
        float displayValue = heartsMode ? health / 2.0F : health;
        String valueStr = this.fastOneDecimal(displayValue);
        String heartSuffix = Settings.showHeartSymbol.isToggled() ? " ❤" : "";
        name = name + " " + color + valueStr + heartSuffix;
        float absorption = entity.getAbsorption();
        if (absorption > 0.0F) {
            float absDisplay = heartsMode ? absorption / 2.0F : absorption;
            String absStr = this.fastOneDecimal(absDisplay);
            String absSuffix = Settings.showHeartSymbol.isToggled() ? " ❤" : "";
            name = name + " §6+" + absStr + absSuffix;
        }

        return name + "§r";
    }

    private String fastOneDecimal(float value) {
        int whole = (int) value;
        if (value == whole) {
            return String.valueOf(whole);
        }

        int tenths = Math.round(value * 10.0F);
        int intPart = tenths / 10;
        int fracPart = Math.abs(tenths % 10);
        return intPart + "." + fracPart;
    }

    private void renderItemStack(ItemStack stack, int xPos, int yPos, TextRenderer fontRenderer) {
        if (stack != null) {
            RenderUtils.renderProjectedItem(stack, xPos, yPos);
            if (this.showEnchants.isToggled()) {
                GlStateManager.pushMatrix();
                try {
                    GlStateManager.scaled(0.5, 0.5, 0.5);
                    GlStateManager.translatef(0.0F, -10.0F, 0.0F);
                    this.renderEnchantText(stack, xPos, yPos, fontRenderer);
                } finally {
                    GlStateManager.popMatrix();
                }
            }

            GlStateManager.disableDepthTest();
            if (stack.size > 1) {
                String countStr = String.valueOf(stack.size);
                fontRenderer.drawWithShadow(countStr, xPos + 17 - fontRenderer.getWidth(countStr), yPos + 9, 16777215);
            }

            if (this.showDurability.isToggled() && stack.isDamageable()) {
                int currentDamage = stack.getDamage();
                if (currentDamage > 0) {
                    int maxDamage = stack.getMaxDamage();
                    float durabilityRatio = 1.0F - (float) currentDamage / maxDamage;
                    RenderUtils.drawDurabilityBar(xPos, yPos, durabilityRatio);
                }
            }

            GlStateManager.enableDepthTest();
        }
    }

    private void renderEnchantText(ItemStack stack, int xPos, int yPos, TextRenderer fontRenderer) {
        Item item = stack.getItem();
        int[] ids;
        String[] abbreviations;
        if (item instanceof ArmorItem) {
            ids = ARMOR_ENCHANT_IDS;
            abbreviations = ARMOR_ENCHANT_ABBR;
        } else if (item instanceof SwordItem) {
            ids = SWORD_ENCHANT_IDS;
            abbreviations = SWORD_ENCHANT_ABBR;
        } else if (item instanceof BowItem) {
            ids = BOW_ENCHANT_IDS;
            abbreviations = BOW_ENCHANT_ABBR;
        } else if (item instanceof ToolItem) {
            ids = TOOL_ENCHANT_IDS;
            abbreviations = TOOL_ENCHANT_ABBR;
        } else {
            ids = MISC_ENCHANT_IDS;
            abbreviations = MISC_ENCHANT_ABBR;
        }

        int drawX = xPos * 2;
        int drawY = yPos - 24;

        for (int i = 0; i < ids.length; i++) {
            int level = EnchantmentHelper.getLevel(ids[i], stack);
            if (level > 0) {
                this.drawEnchantLine(fontRenderer, abbreviations[i], level, drawX, drawY);
                drawY += 8;
            }
        }
    }

    private void drawEnchantLine(TextRenderer fontRenderer, String abbreviation, int level, int x, int y) {
        fontRenderer.drawWithShadow(abbreviation, x, y, 16777215);
        int advance = fontRenderer.getWidth(abbreviation);
        fontRenderer.drawWithShadow(String.valueOf(level), x + advance, y, this.colorForEnchantLevel(level));
    }

    private static final int[] ENCHANT_COLORS = {16777215, 5636095, 43690, 11141290, 16755200};

    private int colorForEnchantLevel(int level) {
        return level >= 1 && level <= ENCHANT_COLORS.length ? ENCHANT_COLORS[level - 1] : 16733695;
    }

    private static class NametagRenderState {
        private LivingEntity player;
        private String displayName;
        private int stringHalfWidth;
        private int teamColor;
        private int relationshipColor;
        private double distanceSq;
        private float baseScale;
        private float yOffset;
        private final ItemStack[] items = new ItemStack[EQUIPMENT_ORDER.length];
        private int totalItems;

        private void updateItems(boolean renderArmor) {
            int count = 0;
            if (renderArmor) {
                for (int slot : EQUIPMENT_ORDER) {
                    ItemStack item = player.getEquipment(slot);
                    if (item != null) items[count++] = item;
                }
            }
            for (int i = count; i < totalItems; i++) items[i] = null;
            totalItems = count;
        }
    }
}
