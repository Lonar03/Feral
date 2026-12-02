package pool.party.feral.script;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import org.lwjgl.Sys;
import pool.party.feral.Feral;
import pool.party.feral.FeralFiles;
import pool.party.feral.module.Module;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.module.setting.impl.TextSetting;
import pool.party.feral.script.model.Entity;
import pool.party.feral.script.model.Image;
import pool.party.feral.script.model.NetworkPlayer;
import pool.party.feral.utility.KeyValueFile;
import pool.party.feral.utility.Utils;

public class Manager extends Module {
    public static ButtonSetting enableHttpRequests;
    public static ButtonSetting enableWebSockets;
    private final TextSetting createScriptName;
    public final String DOCUMENTATION_URL = "https://blowsy.gitbook.io/raven";
    private final KeyValueFile config = new KeyValueFile(new File(FeralFiles.DIR, "settings.txt").getPath());
    private final String SEPARATOR = ":";
    private final String SEPARATOR_FULL = ": ";
    private long lastLoad = 0L;

    public Manager() {
        super("Manager", Module.category.scripts);
        this.registerSetting(
                this.createScriptName =
                        new TextSetting("Script name", "", "Type a script name...", 32, this::createScript));
        this.registerSetting(new ButtonSetting("Create script", this::createScript));
        this.registerSetting(new ButtonSetting("Load scripts", () -> {
            if (Feral.scriptManager.compiler == null) {
                Utils.sendMessage("&cCompiler error, JDK not found");
            } else {
                long currentTimeMillis = System.currentTimeMillis();
                if (Utils.timeBetween(this.lastLoad, currentTimeMillis) > 1500L) {
                    this.lastLoad = currentTimeMillis;
                    this.loadScripts(currentTimeMillis);
                } else {
                    Utils.sendMessage("&cYou are on cooldown.");
                }
            }
        }));
        this.registerSetting(new ButtonSetting("Open folder", () -> {
            try {
                Desktop.getDesktop().open(Feral.scriptManager.directory);
            } catch (IOException ex) {
                Feral.scriptManager.directory.mkdirs();
                Utils.sendMessage("&cError locating folder, recreated.");
            }
        }));
        this.registerSetting(new ButtonSetting("View documentation", () -> {
            try {
                Desktop.getDesktop().browse(new URI("https://blowsy.gitbook.io/raven"));
            } catch (Throwable t) {
                Sys.openURL("https://blowsy.gitbook.io/raven");
            }
        }));
        this.registerSetting(new DescriptionSetting("Privacy"));
        this.registerSetting(enableHttpRequests = new ButtonSetting("Enable http requests", true));
        this.registerSetting(enableWebSockets = new ButtonSetting("Enable websockets", true));
        this.canBeEnabled = false;
        this.ignoreOnSave = true;
        this.retrieveSettings();
    }

    @Override
    public void guiButtonToggled(ButtonSetting s) {
        this.updateSettingFile();
    }

    private boolean updateSettingFile() {
        return this.config.set("enable-http-requests", String.valueOf(enableHttpRequests.isToggled()))
                & this.config.set("enable-websockets", String.valueOf(enableWebSockets.isToggled()));
    }

    public void loadScripts(long ms) {
        Feral.scriptManager.loadScripts();
        if (Feral.scriptManager.scripts.isEmpty()) {
            Utils.sendMessage("&7No scripts found.");
        } else {
            double timeTaken = Utils.round((System.currentTimeMillis() - ms) / 1000.0, 1);
            Utils.sendMessage("&7Loaded &b"
                    + Feral.scriptManager.scripts.size()
                    + " &7script"
                    + (Feral.scriptManager.scripts.size() == 1 ? "" : "s")
                    + " in &b"
                    + Utils.asWholeNum(timeTaken)
                    + "&7s.");
        }

        Entity.clearCache();
        NetworkPlayer.clearCache();
        Image.clearCache();
        ScriptDefaults.reloadModules();
        if (Feral.currentProfile != null && Feral.currentProfile.getModule() != null) {
            Feral.currentProfile.getModule().saved = false;
        }
    }

    private void retrieveSettings() {
        String requestState = this.config.get("enable-http-requests");
        String webSocketsState = this.config.get("enable-websockets");
        if (requestState != null) {
            enableHttpRequests.setEnabled(this.parseBoolean(requestState, true));
        }

        if (webSocketsState != null) {
            enableWebSockets.setEnabled(this.parseBoolean(webSocketsState, true));
        }
    }

    private boolean parseBoolean(String parse, boolean defaultVal) {
        try {
            return Boolean.parseBoolean(parse);
        } catch (Exception e) {
            return defaultVal;
        }
    }

    private void createScript() {
        if (Feral.scriptManager != null) {
            String scriptName = Feral.scriptManager.createScript(this.createScriptName.getText());
            if (scriptName != null) {
                this.createScriptName.setText("");
                Utils.sendMessage("&7Created script: &b" + scriptName);
            }
        }
    }
}
