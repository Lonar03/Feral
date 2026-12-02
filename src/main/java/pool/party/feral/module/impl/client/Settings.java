package pool.party.feral.module.impl.client;

import net.minecraft.client.gui.screen.game.ChatScreen;
import net.minecraft.client.gui.screen.game.inventory.SurvivalInventoryScreen;
import pool.party.feral.Feral;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.utility.CapeManager;
import pool.party.feral.utility.HypixelMaps;
import pool.party.feral.utility.ReloadResult;
import pool.party.feral.utility.Theme;
import pool.party.feral.utility.Utils;
import pool.party.feral.utility.font.FontManager;

public class Settings extends Module {
    public static SliderSetting customCapes;
    public static SliderSetting defaultTheme;
    public static ButtonSetting addBracketsToDistance;
    public static ButtonSetting hideFirstPersonESP;
    public static ButtonSetting setChatAsInventory;
    public static ButtonSetting showHealthAsHearts;
    public static ButtonSetting showHeartSymbol;
    public static ButtonSetting weaponAxe;
    public static ButtonSetting weaponEnchanted;
    public static ButtonSetting weaponFist;
    public static ButtonSetting weaponHoe;
    public static ButtonSetting weaponRod;
    public static ButtonSetting weaponShovel;
    public static ButtonSetting weaponStick;
    public static ButtonSetting rotateBody;
    public static ButtonSetting fullBody;
    public static SliderSetting randomYawFactor;
    public static SliderSetting aimClosestPoint;
    public static SliderSetting hittableHurtTime;
    public static ButtonSetting sendMessage;
    public static ButtonSetting keepUnsavedChanges;
    public static SliderSetting offset;
    public static SliderSetting timeMultiplier;

    public Settings() {
        super("Settings", Module.category.client, 0);
        this.liteModule = true;
        CapeManager.reloadCustomCapes();
        this.registerSetting(new DescriptionSetting("General"));
        this.registerSetting(customCapes = new SliderSetting("Custom cape", 0, CapeManager.getCapeOptions()));
        this.registerSetting(
                defaultTheme = new SliderSetting("Default theme", Theme.Cherry.ordinal() - 1, Theme.THEMES_STRING));
        this.registerSetting(hittableHurtTime = new SliderSetting("Hittable hurt time", 3.0, 0.0, 8.0, 1.0));
        this.registerSetting(aimClosestPoint = new SliderSetting("Aim closest point", "%", 90.0, 0.0, 100.0, 2.0));
        this.registerSetting(addBracketsToDistance = new ButtonSetting("Add brackets to distance", false));
        this.registerSetting(hideFirstPersonESP = new ButtonSetting("Hide first person self ESP", true));
        this.registerSetting(setChatAsInventory = new ButtonSetting("Set chat as inventory", false));
        this.registerSetting(showHealthAsHearts = new ButtonSetting("Show health as hearts", false));
        this.registerSetting(showHeartSymbol = new ButtonSetting("Show heart symbol", false));
        this.registerSetting(new DescriptionSetting("Extra weapons"));
        this.registerSetting(weaponAxe = new ButtonSetting("Axe", false));
        this.registerSetting(weaponEnchanted = new ButtonSetting("Enchanted", false));
        this.registerSetting(weaponFist = new ButtonSetting("Fist", false));
        this.registerSetting(weaponHoe = new ButtonSetting("Hoe", false));
        this.registerSetting(weaponRod = new ButtonSetting("Rod", false));
        this.registerSetting(weaponShovel = new ButtonSetting("Shovel", false));
        this.registerSetting(weaponStick = new ButtonSetting("Stick", true));
        this.registerSetting(new DescriptionSetting("Rotations"));
        this.registerSetting(rotateBody = new ButtonSetting("Rotate body", true));
        this.registerSetting(fullBody = new ButtonSetting("Full body", false));
        this.registerSetting(randomYawFactor = new SliderSetting("Random yaw factor", 0.0, 0.0, 10.0, 1.0));
        this.registerSetting(new DescriptionSetting("Profiles"));
        this.registerSetting(sendMessage = new ButtonSetting("Send message on enable", true));
        this.registerSetting(keepUnsavedChanges = new ButtonSetting("Keep unsaved changes", false));
        this.registerSetting(new DescriptionSetting("Theme colors"));
        this.registerSetting(offset = new SliderSetting("Offset", 0.5, -3.0, 3.0, 0.1));
        this.registerSetting(timeMultiplier = new SliderSetting("Time multiplier", 0.5, 0.1, 4.0, 0.1));
        this.registerSetting(new DescriptionSetting("Resources"));
        this.registerSetting(new ButtonSetting("Open fonts folder", Settings::openFontsFolder));
        this.registerSetting(new ButtonSetting("Load fonts", Settings::loadFonts));
        this.registerSetting(new ButtonSetting("Open capes folder", Settings::openCapesFolder));
        this.registerSetting(new ButtonSetting("Load capes", Settings::loadCapes));
        this.registerSetting(new ButtonSetting("Reload map data", HypixelMaps::reloadFromSettings));
        this.canBeEnabled = false;
    }

    @Override
    public void guiButtonToggled(ButtonSetting setting) {
        if (setting == keepUnsavedChanges && Feral.profileManager != null) {
            Feral.profileManager.setKeepUnsavedChanges(setting.isToggled());
        }
    }

    private static void openFontsFolder() {
        if (!FontManager.openFontDirectory()) {
            Utils.sendMessage("&cCould not open fonts folder: &7"
                    + FontManager.getFontDirectory().getAbsolutePath());
        }
    }

    private static void loadFonts() {
        ReloadResult result = FontManager.reloadCustomFonts();
        if (ModuleManager.hud != null) {
            ModuleManager.sort();
        }

        sendReloadMessage("font", result.getLoaded(), result.getFailed());
    }

    private static void openCapesFolder() {
        if (!CapeManager.openCapeDirectory()) {
            Utils.sendMessage("&cCould not open capes folder: &7"
                    + CapeManager.getCapeDirectory().getAbsolutePath());
        }
    }

    private static void loadCapes() {
        ReloadResult result = CapeManager.reloadCustomCapes();
        customCapes.setOptions(CapeManager.getCapeOptions());
        sendReloadMessage("cape", result.getLoaded(), result.getFailed());
    }

    private static void sendReloadMessage(String resourceName, int loaded, int failed) {
        String plural = loaded == 1 ? "" : "s";
        String message = "&7Loaded &b" + loaded + " &7custom " + resourceName + plural + ".";
        if (failed > 0) {
            message = message + " &c" + failed + " failed.";
        }

        Utils.sendMessage(message);
    }

    public static boolean inInventory() {
        return mc.screen instanceof SurvivalInventoryScreen
                ? true
                : mc.screen instanceof ChatScreen && setChatAsInventory.isToggled();
    }
}
