package pool.party.feral.clickgui.components.impl;

import com.mojang.authlib.GameProfile;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiElement;
import net.minecraft.client.network.PlayerInfo;
import net.minecraft.client.render.platform.GlStateManager;
import net.minecraft.resource.Identifier;
import org.lwjgl.opengl.GL11;
import pool.party.feral.module.setting.impl.PlayerListSetting;
import pool.party.feral.utility.PlayerRelationsManager;
import pool.party.feral.utility.PlayerSkinCache;
import pool.party.feral.utility.RenderUtils;

public class PlayerListComponent extends AbstractEntryListComponent<PlayerRelationsManager.PlayerEntry> {
    private final PlayerListSetting setting;
    private Map<String, PlayerInfo> playerInfoMap = new HashMap<>();

    public PlayerListComponent(PlayerListSetting setting, ModuleComponent moduleComponent, float o) {
        super(moduleComponent, o, setting.getPlaceholder(), setting.getMaxLength());
        this.setting = setting;
    }

    @Override
    protected String getSettingName() {
        return this.setting.getName();
    }

    @Override
    protected List<PlayerRelationsManager.PlayerEntry> getEntries() {
        return this.setting.getEntries();
    }

    @Override
    protected boolean addEntry(String typed) {
        return this.setting.addPlayer(typed);
    }

    @Override
    protected void removeEntry(PlayerRelationsManager.PlayerEntry entry) {
        this.setting.removePlayer(entry.getKey());
    }

    @Override
    protected void beforeRenderRows() {
        this.playerInfoMap = this.getPlayerInfoMap();
    }

    @Override
    public boolean isBaseVisible() {
        return this.setting.visible;
    }

    @Override
    public String getGroupName() {
        return this.setting.group != null ? this.setting.group.getName() : "";
    }

    public void onExternalDataChanged() {
        this.clampSelectedScroll();
    }

    @Override
    protected void renderEntryRow(
            PlayerRelationsManager.PlayerEntry entry, float left, float right, float rowTop, int bgColor) {
        RenderUtils.drawRect(left, rowTop, right, rowTop + ROW_HEIGHT - 1.0F, bgColor);
        this.renderPlayerHead(entry, this.playerInfoMap.get(entry.getKey()), left + 2.0F, rowTop + 1.5F);
        drawScaledText(
                entry.getDisplayName(),
                left + 13f,
                centeredScaledTextY(rowTop, 11f, 0.56f),
                -3355444,
                0.56f,
                right - 11f);
        drawCloseIcon(right, rowTop);
    }

    private void renderPlayerHead(PlayerRelationsManager.PlayerEntry entry, PlayerInfo playerInfo, float x, float y) {
        Identifier skin = this.getSkin(entry, playerInfo);
        if (skin != null) {
            boolean depthEnabled = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
            boolean blendEnabled = GL11.glIsEnabled(GL11.GL_BLEND);
            boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);

            try {
                RenderUtils.prepareGuiTextureRenderState();
                Minecraft.getInstance().getTextureManager().bind(skin);
                GlStateManager.color4f(1.0F, 1.0F, 1.0F, 1.0F);
                GuiElement.drawTexture((int) x, (int) y, 8.0F, 8.0F, 8, 8, 8, 8, 64.0F, 64.0F);
                GuiElement.drawTexture((int) x, (int) y, 40.0F, 8.0F, 8, 8, 8, 8, 64.0F, 64.0F);
            } finally {
                RenderUtils.restoreGuiRenderState(depthEnabled, blendEnabled, depthMask);
            }
        }
    }

    private Identifier getSkin(PlayerRelationsManager.PlayerEntry entry, PlayerInfo playerInfo) {
        return PlayerSkinCache.getSkin(entry.getDisplayName(), playerInfo);
    }

    private Map<String, PlayerInfo> getPlayerInfoMap() {
        Map<String, PlayerInfo> playerInfoMap = new HashMap<>();
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getNetworkHandler() == null) {
            return playerInfoMap;
        }

        for (PlayerInfo playerInfo : minecraft.getNetworkHandler().getOnlinePlayers()) {
            if (playerInfo != null) {
                GameProfile profile = playerInfo.getProfile();
                if (profile != null && profile.getName() != null) {
                    playerInfoMap.put(profile.getName().toLowerCase(), playerInfo);
                }
            }
        }

        return playerInfoMap;
    }
}
