package pool.party.feral.module.impl.player;

import java.util.List;
import net.minecraft.client.gui.screen.game.inventory.InventoryMenuScreen;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import net.minecraft.client.render.Window;
import net.minecraft.inventory.menu.ChestMenu;
import net.minecraft.network.packet.s2c.play.CloseInventoryMenuS2CPacket;
import net.minecraft.resource.Identifier;
import pool.party.feral.clickgui.HudPositionEditor;
import pool.party.feral.event.ReceivePacketEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.module.setting.impl.StringListSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.HudPosition;
import pool.party.feral.utility.RenderUtils;

public class HideWindow extends Module {
    private static final String ICON_PATH = "/assets/feral/textures/gui/tv_off.png";
    private static final int ICON_BASE_SIZE = 16;
    private static final float DEFAULT_RELATIVE_X = 0.5F;
    private static final float DEFAULT_RELATIVE_Y = 0.05F;
    private static final int EDIT_OUTLINE_COLOR = -1;
    private final ColorSetting iconColor;
    private final SliderSetting iconScale;
    private final ButtonSetting onlyWhileCrouching;
    private final ButtonSetting whitelist;
    private final StringListSetting whitelistEntries;
    private InventoryMenuScreen hiddenGui;
    private final HudPosition position = HudPosition.relative(0.5F, 0.05F);

    public HideWindow() {
        super("Hide Window", Module.category.player);
        this.registerSetting(this.iconColor = new ColorSetting("Icon color", 255, 255, 255));
        this.registerSetting(this.iconScale = new SliderSetting("Icon scale", 1.0, 0.5, 3.0, 0.1));
        this.registerSetting(new ButtonSetting("Edit position", () -> mc.openScreen(new HideWindow.EditScreen())));
        this.registerSetting(this.onlyWhileCrouching = new ButtonSetting("Only while crouching", false));
        this.registerSetting(this.whitelist = new ButtonSetting("Whitelist", false));
        this.registerSetting(
                this.whitelistEntries = new StringListSetting("Whitelist names", "e.g. Upgrades & Traps", 128));
        this.whitelistEntries.visible = false;
    }

    @Override
    public String getInfo() {
        return this.hiddenGui != null ? "Hidden" : "";
    }

    @Override
    public void guiUpdate() {
        this.whitelistEntries.setVisible(this.whitelist.isToggled(), this);
    }

    @Override
    public void onDisable() {
        if (this.hiddenGui != null && mc.player != null) {
            mc.player.closeMenu();
        }

        this.hiddenGui = null;
    }

    @ForgeEvents.SubscribeEvent(priority = ForgeEvents.EventPriority.HIGHEST)
    public void onGuiOpen(ForgeEvents.GuiOpenEvent event) {
        if (event.gui != null && mc.player != null) {
            if (event.gui instanceof InventoryMenuScreen && !(event.gui instanceof SurvivalInventoryScreen)) {
                if (mc.screen instanceof InventoryMenuScreen) {
                    this.hiddenGui = null;
                } else {
                    InventoryMenuScreen gui = (InventoryMenuScreen) event.gui;
                    if (!this.onlyWhileCrouching.isToggled() || mc.player.isSneaking()) {
                        if (!this.whitelist.isToggled() || this.matchesWhitelist(gui)) {
                            this.hiddenGui = gui;
                            mc.player.menu = this.hiddenGui.menu;
                            event.setCanceled(true);
                        }
                    }
                }
            } else {
                if (event.gui instanceof SurvivalInventoryScreen && this.hiddenGui != null) {
                    event.gui = this.hiddenGui;
                    this.hiddenGui = null;
                }
            }
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onReceivePacket(ReceivePacketEvent event) {
        if (event.getPacket() instanceof CloseInventoryMenuS2CPacket) {
            this.hiddenGui = null;
        }
    }

    @ForgeEvents.SubscribeEvent
    public void onWorldLoad(ForgeEvents.WorldEvent.Load event) {
        this.hiddenGui = null;
    }

    @ForgeEvents.SubscribeEvent
    public void onRenderTick(ForgeEvents.TickEvent.RenderTickEvent event) {
        if (event.phase == ForgeEvents.TickEvent.Phase.END) {
            if (this.hiddenGui != null && mc.screen == null && !mc.options.debugEnabled) {
                this.renderIcon(false);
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

    private void renderIcon(boolean editing) {
        this.position.sync();
        Identifier icon = RenderUtils.getIcon("/assets/feral/textures/gui/tv_off.png");
        if (icon != null) {
            float scale = (float) this.iconScale.getInput();
            int size = Math.round(16.0F * scale);
            float drawX = this.position.getX() - size / 2.0F;
            float drawY = this.position.getY() - size / 2.0F;
            RenderUtils.drawIcon(icon, drawX, drawY, size, 0xFF000000 | this.iconColor.getRGB());
            if (editing) {
                float outLeft = drawX - 2.0F;
                float outTop = drawY - 2.0F;
                float outRight = drawX + size + 2.0F;
                float outBottom = drawY + size + 2.0F;
                RenderUtils.drawRect(outLeft, outTop, outRight, outTop + 1.0F, -1);
                RenderUtils.drawRect(outLeft, outBottom - 1.0F, outRight, outBottom, -1);
                RenderUtils.drawRect(outLeft, outTop, outLeft + 1.0F, outBottom, -1);
                RenderUtils.drawRect(outRight - 1.0F, outTop, outRight, outBottom, -1);
            }
        }
    }

    private boolean matchesWhitelist(InventoryMenuScreen gui) {
        List<String> entries = this.whitelistEntries.getEntries();
        if (entries.isEmpty()) {
            return false;
        }

        String title = getContainerTitle(gui);
        if (title.isEmpty()) {
            return false;
        }

        String lower = title.toLowerCase();

        for (String name : entries) {
            if (lower.contains(name.toLowerCase())) {
                return true;
            }
        }

        return false;
    }

    private static String getContainerTitle(InventoryMenuScreen gui) {
        return gui.menu instanceof ChestMenu
                ? ((ChestMenu) gui.menu).getChest().getDisplayName().getString()
                : "";
    }

    private class EditScreen extends HudPositionEditor {
        private EditScreen() {
            super("Drag the icon to reposition it.", 10);
        }

        @Override
        protected void syncAnchor(Window window) {
            HideWindow.this.position.sync(window);
        }

        @Override
        protected float anchorX() {
            return HideWindow.this.position.getX();
        }

        @Override
        protected float anchorY() {
            return HideWindow.this.position.getY();
        }

        @Override
        protected void drawPreview(float x, float y, Window window) {
            HideWindow.this.position.setAbsolute(x, y, window);
            HideWindow.this.renderIcon(true);
        }

        @Override
        protected boolean hitsPreview(int mouseX, int mouseY) {
            float scale = (float) HideWindow.this.iconScale.getInput();
            int size = Math.round(16.0F * scale);
            float minX = HideWindow.this.position.getX() - size / 2.0F - 2.0F;
            float minY = HideWindow.this.position.getY() - size / 2.0F - 2.0F;
            float maxX = HideWindow.this.position.getX() + size / 2.0F + 2.0F;
            float maxY = HideWindow.this.position.getY() + size / 2.0F + 2.0F;
            return mouseX >= minX && mouseX <= maxX && mouseY >= minY && mouseY <= maxY;
        }

        @Override
        protected void resetAnchor() {
            HideWindow.this.resetPosition();
        }
    }
}
