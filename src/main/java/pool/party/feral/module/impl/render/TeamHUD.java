package pool.party.feral.module.impl.render;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.render.TextRenderer;
import net.minecraft.client.render.Window;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import pool.party.feral.clickgui.HudPositionEditor;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.Theme;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.team.TeammateInfo;
import pool.party.feral.utility.team.TeammateTracker;

/**
 * Shows a card per teammate with health, armor, effects and a status. The data comes from {@link TeammateTracker};
 * this class only lays it out and draws it, so new information goes in the tracker and {@link TeammateInfo}.
 */
public class TeamHUD extends Module {
    private static final int DEFAULT_X = 5;
    private static final int DEFAULT_Y = 100;
    private static final int PADDING = 4;
    private static final int GAP = 3;
    private static final int MIN_WIDTH = 100;
    private static final int BAR_HEIGHT = 3;
    private static final int ITEM_SIZE = 16;

    private final SliderSetting theme;
    private final SliderSetting maxPlayers;
    private final ButtonSetting showSelf;
    private final ButtonSetting showHealth;
    private final ButtonSetting showArmor;
    private final ButtonSetting showEffects;
    private final ButtonSetting showStatus;
    private final ButtonSetting showDistance;
    private final ButtonSetting healthColor;
    private final TeammateTracker tracker = new TeammateTracker();
    public int posX = DEFAULT_X;
    public int posY = DEFAULT_Y;

    public TeamHUD() {
        super("TeamHUD", Module.category.render);
        this.registerSetting(this.theme = new SliderSetting("Theme", 0, Theme.THEMES_SETTING));
        this.registerSetting(new ButtonSetting("Edit position", () -> mc.openScreen(new TeamHUD.EditScreen())));
        this.registerSetting(this.maxPlayers = new SliderSetting("Max players", 4, 1, 8, 1));
        this.registerSetting(this.showSelf = new ButtonSetting("Show self", false));
        this.registerSetting(this.showHealth = new ButtonSetting("Show health", true));
        this.registerSetting(this.showArmor = new ButtonSetting("Show armor", true));
        this.registerSetting(this.showEffects = new ButtonSetting("Show effects", true));
        this.registerSetting(this.showStatus = new ButtonSetting("Show status", true));
        this.registerSetting(this.showDistance = new ButtonSetting("Show distance", true));
        this.registerSetting(this.healthColor = new ButtonSetting("Traditional health color", true));
    }

    @Override
    public void onUpdate() {
        this.tracker.update(this.showSelf.isToggled());
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END && Utils.nullCheck()) {
            if (mc.screen == null && !mc.options.debugEnabled) {
                this.drawCards(this.tracker.getTeammates(), true);
            }
        }
    }

    /**
     * Draws the cards from top to bottom at {@link #posX}, {@link #posY} and returns the total height. With
     * {@code draw == false} nothing is drawn, which the edit screen uses to measure the click area.
     */
    private int drawCards(List<TeammateInfo> teammates, boolean draw) {
        int width = this.cardWidth(teammates);
        int y = this.posY;
        int count = Math.min(teammates.size(), (int) this.maxPlayers.getInput());
        for (int i = 0; i < count; i++) {
            y += this.drawCard(teammates.get(i), this.posX, y, width, draw) + GAP;
        }
        return count == 0 ? 0 : y - GAP - this.posY;
    }

    /** One card. Each "row" adds to y; returns the card's height. */
    private int drawCard(TeammateInfo info, int x, int top, int width, boolean draw) {
        TextRenderer font = mc.textRenderer;
        int height = this.cardHeight(info);
        int right = x + width;
        int textColor = info.inRange ? 0xFFFFFFFF : 0xFF808080;
        if (draw) {
            RenderUtils.drawRoundedRectangle(x, top, right, top + height, 4.0F, 0x78000000);
            RenderUtils.drawRect(
                    x, top + 2, x + 2, top + height - 2, Theme.getGradient((int) this.theme.getInput(), 0.0));
        }

        int y = top + PADDING;
        int textX = x + PADDING + 2;

        // Row: name on the left, health number on the right.
        if (draw) {
            font.draw(info.displayName, textX, y, textColor, true);
            if (this.showHealth.isToggled()) {
                String hp = this.healthText(info);
                font.draw(hp, right - PADDING - font.getWidth(hp), y, this.healthColor(info), true);
            }
        }
        y += font.fontHeight + 1;

        // Row: health bar, with absorption in gold on top.
        if (this.showHealth.isToggled()) {
            if (draw) {
                int barRight = right - PADDING;
                int barWidth = barRight - textX;
                RenderUtils.drawRect(textX, y, barRight, y + BAR_HEIGHT, 0xFF303030);
                RenderUtils.drawRect(
                        textX, y, textX + barWidth * info.healthRatio(), y + BAR_HEIGHT, this.healthColor(info));
                if (info.absorption > 0.0F && info.maxHealth > 0.0F) {
                    float ratio = Math.min(1.0F, info.absorption / info.maxHealth);
                    RenderUtils.drawRect(textX, y, textX + barWidth * ratio, y + 1, 0xFFFFC800);
                }
            }
            y += BAR_HEIGHT + 2;
        }

        // Row: status and/or distance.
        String infoLine = this.infoLine(info);
        if (!infoLine.isEmpty()) {
            if (draw) {
                font.draw(infoLine, textX, y, info.status.isEmpty() ? 0xFFAAAAAA : info.statusColor, true);
            }
            y += font.fontHeight + 1;
        }

        // Row: effects, one per line.
        if (this.showEffects.isToggled()) {
            for (String effect : info.effects) {
                if (draw) {
                    font.draw(effect, textX, y, 0xFFAAAAFF, true);
                }
                y += font.fontHeight + 1;
            }
        }

        // Row: armor icons. Drawn last because item rendering changes GL state.
        if (this.showArmor.isToggled() && this.hasArmor(info)) {
            if (draw) {
                for (int i = 0; i < 4; i++) {
                    RenderUtils.drawItem(info.armor[i], textX + i * ITEM_SIZE, y);
                }
            }
            y += ITEM_SIZE;
        }

        return height;
    }

    /** Same rows as drawCard, only adding heights. Keep the two in sync when adding a row. */
    private int cardHeight(TeammateInfo info) {
        int lineHeight = mc.textRenderer.fontHeight + 1;
        int height = PADDING + lineHeight;
        if (this.showHealth.isToggled()) {
            height += BAR_HEIGHT + 2;
        }
        if (!this.infoLine(info).isEmpty()) {
            height += lineHeight;
        }
        if (this.showEffects.isToggled()) {
            height += info.effects.size() * lineHeight;
        }
        if (this.showArmor.isToggled() && this.hasArmor(info)) {
            height += ITEM_SIZE;
        }
        return height + PADDING - 1;
    }

    /** All cards share the width of the widest one so they line up. */
    private int cardWidth(List<TeammateInfo> teammates) {
        TextRenderer font = mc.textRenderer;
        int width = MIN_WIDTH;
        for (TeammateInfo info : teammates) {
            int nameRow = font.getWidth(info.displayName) + 6;
            if (this.showHealth.isToggled()) {
                nameRow += font.getWidth(this.healthText(info));
            }
            width = Math.max(width, nameRow);
            width = Math.max(width, font.getWidth(this.infoLine(info)));
            if (this.showEffects.isToggled()) {
                for (String effect : info.effects) {
                    width = Math.max(width, font.getWidth(effect));
                }
            }
        }
        return width + PADDING * 2 + 2;
    }

    private String infoLine(TeammateInfo info) {
        String line = this.showStatus.isToggled() ? info.status : "";
        if (this.showDistance.isToggled() && info.distance > 0.0) {
            line = (line.isEmpty() ? "" : line + "  ") + Math.round(info.distance) + "m";
        }
        return line;
    }

    private String healthText(TeammateInfo info) {
        float total = info.health + info.absorption;
        return (total % 1.0F == 0.0F ? String.valueOf((int) total) : String.format("%.1f", total)) + " HP";
    }

    private int healthColor(TeammateInfo info) {
        if (this.healthColor.isToggled()) {
            // Green at full health, through yellow, to red when low.
            return Color.HSBtoRGB(info.healthRatio() / 3.0F, 1.0F, 1.0F);
        }
        return Theme.getGradient((int) this.theme.getInput(), 0.0);
    }

    private boolean hasArmor(TeammateInfo info) {
        for (ItemStack stack : info.armor) {
            if (stack != null) {
                return true;
            }
        }
        return false;
    }

    /** Fake teammates for the edit screen, used when nobody real is around. */
    private List<TeammateInfo> previewTeammates() {
        if (!this.tracker.getTeammates().isEmpty()) {
            return this.tracker.getTeammates();
        }
        List<TeammateInfo> preview = new ArrayList<>();
        TeammateInfo first = new TeammateInfo("Teammate1");
        first.displayName = "§aTeammate1";
        first.health = 14.0F;
        first.absorption = 4.0F;
        first.inRange = true;
        first.distance = 12.0;
        first.armor[0] = new ItemStack(Items.IRON_HELMET);
        first.armor[1] = new ItemStack(Items.IRON_CHESTPLATE);
        first.armor[2] = new ItemStack(Items.IRON_LEGGINGS);
        first.armor[3] = new ItemStack(Items.IRON_BOOTS);
        first.effects.add("Speed 2 0:32");
        preview.add(first);

        TeammateInfo second = new TeammateInfo("Teammate2");
        second.displayName = "§aTeammate2";
        second.health = 4.0F;
        second.status = "DOWNED";
        second.statusColor = 0xFFFF5555;
        preview.add(second);
        return preview;
    }

    private class EditScreen extends HudPositionEditor {
        private EditScreen() {
            super("Drag the team HUD to reposition it.", 20);
        }

        @Override
        protected void syncAnchor(Window window) {}

        @Override
        protected float anchorX() {
            return TeamHUD.this.posX;
        }

        @Override
        protected float anchorY() {
            return TeamHUD.this.posY;
        }

        @Override
        protected void drawPreview(float x, float y, Window window) {
            TeamHUD.this.posX = (int) x;
            TeamHUD.this.posY = (int) y;
            TeamHUD.this.drawCards(TeamHUD.this.previewTeammates(), true);
        }

        @Override
        protected boolean hitsPreview(int mouseX, int mouseY) {
            List<TeammateInfo> preview = TeamHUD.this.previewTeammates();
            int width = TeamHUD.this.cardWidth(preview);
            int height = TeamHUD.this.drawCards(preview, false);
            return mouseX >= TeamHUD.this.posX
                    && mouseX <= TeamHUD.this.posX + width
                    && mouseY >= TeamHUD.this.posY
                    && mouseY <= TeamHUD.this.posY + height;
        }

        @Override
        protected void resetAnchor() {
            TeamHUD.this.posX = DEFAULT_X;
            TeamHUD.this.posY = DEFAULT_Y;
        }
    }
}
