package pool.party.feral.utility.profile;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.Writer;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import pool.party.feral.Feral;
import pool.party.feral.FeralFiles;
import pool.party.feral.clickgui.ClickGui;
import pool.party.feral.clickgui.components.impl.CategoryComponent;
import pool.party.feral.event.PostProfileLoadEvent;
import pool.party.feral.module.Module;
import pool.party.feral.module.ModuleManager;
import pool.party.feral.module.impl.client.Gui;
import pool.party.feral.module.impl.client.Relationships;
import pool.party.feral.module.impl.client.Settings;
import pool.party.feral.module.impl.minigames.BedWars;
import pool.party.feral.module.impl.minigames.SkyWars;
import pool.party.feral.module.impl.player.FastPlace;
import pool.party.feral.module.impl.player.HideWindow;
import pool.party.feral.module.impl.player.Scaffold;
import pool.party.feral.module.impl.render.HUD;
import pool.party.feral.module.impl.render.PotionHUD;
import pool.party.feral.module.impl.render.Radar;
import pool.party.feral.module.impl.render.TargetHUD;
import pool.party.feral.module.impl.render.TeamHUD;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.BlockListSetting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.ColorSetting;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.module.setting.impl.StringListSetting;
import pool.party.feral.module.setting.impl.TextSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.utility.IMinecraftInstance;
import pool.party.feral.utility.Utils;

public class ProfileManager implements IMinecraftInstance {
    private static final String DEFAULT_PROFILE_NAME = "default";
    private static final char[] INVALID_PROFILE_NAME_CHARS = new char[] {'\\', '/', ':', '*', '?', '"', '<', '>', '|'};
    private static final String CONFIG_DIR = new File(FeralFiles.DIR, "settings.txt").getPath();
    private static final String SEPARATOR = ":";
    private static final String SEPARATOR_FULL = ": ";
    private static final String DEFAULT_PROFILE_KEY = "default-profile";
    private static final String KEEP_UNSAVED_CHANGES_KEY = "keep-unsaved-changes";
    private static final String AUTO_SAVE_KEY = "autoSave";
    private static final long AUTO_SAVE_INTERVAL_NANOS = 2000000000L;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public File directory;
    public List<Profile> profiles = new ArrayList<>();
    private final Path draftFile;
    private final JsonObject safeWalkDefaults;
    private JsonObject savedSnapshot;
    private long lastAutoSaveCheck = System.nanoTime();

    public ProfileManager() {
        Settings.keepUnsavedChanges.setEnabled(Boolean.parseBoolean(this.retrieveSetting("keep-unsaved-changes")));
        this.safeWalkDefaults = getJsonObject(ModuleManager.safeWalk);
        this.draftFile = Paths.get(CONFIG_DIR).resolveSibling("profile-draft.json");
        this.directory = new File(FeralFiles.DIR, "profiles");
        if (!this.directory.exists()) {
            boolean success = this.directory.mkdirs();
            if (!success) {
                System.out.println("There was an issue creating profiles directory.");
                return;
            }
        }

        if (this.getProfileFiles().isEmpty()) {
            this.saveProfile(new Profile("default", 0));
        }
    }

    public boolean saveProfile(Profile profile) {
        return this.saveProfile(profile, this.captureProfile(profile));
    }

    private boolean saveProfile(Profile profile, JsonObject snapshot) {
        JsonObject profileJson = new JsonObject();
        profileJson.add("keybind", snapshot.get("keybind"));
        profileJson.addProperty("autoSave", profile.getModule().autoSave.isToggled());
        profileJson.add("modules", snapshot.get("modules"));

        try {
            writeProfileJson(new File(this.directory, profile.getName() + ".json").toPath(), profileJson);
        } catch (IOException e) {
            this.failedMessage("save", profile.getName());
            e.printStackTrace();
            return false;
        }

        if (profile == Feral.currentProfile) {
            this.savedSnapshot = snapshot;
        }

        profile.getModule().saved = true;
        return true;
    }

    private JsonObject captureProfile(Profile profile) {
        JsonObject jsonObject = new JsonObject();
        jsonObject.addProperty("keybind", profile.getModule().getKeycode());
        JsonArray modules = new JsonArray();

        for (Module module : Feral.moduleManager.getModules()) {
            if (!module.ignoreOnSave || shouldSaveModuleStateOnly(module)) {
                JsonObject moduleInformation =
                        module.ignoreOnSave ? getModuleStateObject(module) : getJsonObject(module);
                modules.add(moduleInformation);
            }
        }

        if (Feral.scriptManager != null && Feral.scriptManager.scripts != null) {
            for (Module module : Feral.scriptManager.scripts.values()) {
                if (!module.ignoreOnSave) {
                    JsonObject moduleInformation = getJsonObject(module);
                    modules.add(moduleInformation);
                }
            }
        }

        jsonObject.add("modules", modules);
        return jsonObject;
    }

    private static JsonObject readProfileJson(Path path) throws IOException {
        try {
            return new JsonParser()
                    .parse(String.join("\n", Files.readAllLines(path, StandardCharsets.UTF_8)))
                    .getAsJsonObject();
        } catch (MalformedInputException e) {
            FileReader reader = new FileReader(path.toFile());

            JsonObject var3;
            try {
                var3 = new JsonParser().parse(reader).getAsJsonObject();
            } catch (Throwable var6) {
                try {
                    reader.close();
                } catch (Throwable var5) {
                    var6.addSuppressed(var5);
                }

                throw var6;
            }

            reader.close();
            return var3;
        }
    }

    private static void writeProfileJson(Path path, JsonObject data) throws IOException {
        Path temporaryFile = Files.createTempFile(path.getParent(), "profile-", ".tmp");

        try {
            Writer writer = Files.newBufferedWriter(temporaryFile, StandardCharsets.UTF_8);

            try {
                GSON.toJson(data, writer);
            } catch (Throwable var13) {
                if (writer != null) {
                    try {
                        writer.close();
                    } catch (Throwable var11) {
                        var13.addSuppressed(var11);
                    }
                }

                throw var13;
            }

            if (writer != null) {
                writer.close();
            }

            try {
                Files.move(temporaryFile, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporaryFile, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporaryFile);
        }
    }

    public void setKeepUnsavedChanges(boolean enabled) {
        if (!this.setSetting("keep-unsaved-changes", enabled ? "true" : null)) {
            Settings.keepUnsavedChanges.setEnabled(!enabled);
            this.failedMessage("update", "Keep unsaved changes");
        }
    }

    public void setAutoSave(Profile profile, boolean enabled) {
        Path path = new File(this.directory, profile.getName() + ".json").toPath();

        try {
            JsonObject profileJson = readProfileJson(path);
            profileJson.addProperty("autoSave", enabled);
            writeProfileJson(path, profileJson);
        } catch (IOException | RuntimeException e) {
            profile.getModule().autoSave.setEnabled(!enabled);
            this.failedMessage("update Auto save for", profile.getName());
            e.printStackTrace();
        }
    }

    public void tickAutoSave() {
        Profile profile = Feral.currentProfile;
        if (profile != null && profile.getModule().autoSave.isToggled()) {
            long now = System.nanoTime();
            if (now - this.lastAutoSaveCheck >= 2000000000L) {
                this.lastAutoSaveCheck = now;
                this.saveAutomatically(profile);
            }
        }
    }

    private boolean saveAutomatically(Profile profile) {
        if (profile != null && profile.getModule().autoSave.isToggled()) {
            JsonObject snapshot = this.captureProfile(profile);
            if (snapshot.equals(this.savedSnapshot)) {
                profile.getModule().saved = true;
                return true;
            } else {
                return this.saveProfile(profile, snapshot);
            }
        } else {
            return true;
        }
    }

    public void saveOnShutdown() {
        Profile profile = Feral.currentProfile;

        try {
            if (profile != null && profile.getModule().autoSave.isToggled() && this.saveAutomatically(profile)) {
                Files.deleteIfExists(this.draftFile);
                return;
            }

            if (profile != null && Settings.keepUnsavedChanges.isToggled()) {
                JsonObject snapshot = this.captureProfile(profile);
                if (!snapshot.equals(this.savedSnapshot)) {
                    snapshot.addProperty("profile", profile.getName());
                    writeProfileJson(this.draftFile, snapshot);
                    return;
                }
            }

            Files.deleteIfExists(this.draftFile);
        } catch (IOException | RuntimeException e) {
            e.printStackTrace();
        }
    }

    public Profile createProfile(String requestedName, int bind) {
        String profileName = this.normalizeProfileName(requestedName);
        String validationError = this.validateProfileName(profileName, null);
        if (validationError != null) {
            Utils.sendMessage("&c" + validationError);
            return null;
        }

        Profile profile = new Profile(profileName, bind);
        if (!this.saveProfile(profile)) {
            return null;
        }

        this.profiles.add(profile);
        this.refreshProfileModules();
        return profile;
    }

    private static JsonObject getJsonObject(Module module) {
        JsonObject moduleInformation = new JsonObject();
        moduleInformation.addProperty(
                "name",
                module.moduleCategory() == Module.category.scripts
                                && !(module instanceof pool.party.feral.script.Manager)
                        ? "sc-" + module.getName()
                        : module.getName());
        if (module.canBeEnabled) {
            moduleInformation.addProperty("enabled", module.isEnabled());
            moduleInformation.addProperty("hidden", module.isHidden());
        }
        if (module.canBeEnabled || module.canBeBound()) {
            moduleInformation.addProperty("keybind", module.getKeycode());
        }

        if (module instanceof HUD) {
            moduleInformation.addProperty("posX", HUD.posX);
            moduleInformation.addProperty("posY", HUD.posY);
            moduleInformation.addProperty("relPosX", HUD.getRelativePosX());
            moduleInformation.addProperty("relPosY", HUD.getRelativePosY());
        } else if (module instanceof TargetHUD) {
            moduleInformation.addProperty("posX", ModuleManager.targetHUD.posX);
            moduleInformation.addProperty("posY", ModuleManager.targetHUD.posY);
        } else if (module instanceof TeamHUD) {
            moduleInformation.addProperty("posX", ((TeamHUD) module).posX);
            moduleInformation.addProperty("posY", ((TeamHUD) module).posY);
        } else if (module instanceof pool.party.feral.module.impl.client.Keystrokes) {
            ((pool.party.feral.module.impl.client.Keystrokes) module).saveProfileData(moduleInformation);
        } else if (module instanceof PotionHUD) {
            PotionHUD potionHUD = (PotionHUD) module;
            moduleInformation.addProperty("posX", potionHUD.getPosX());
            moduleInformation.addProperty("posY", potionHUD.getPosY());
            moduleInformation.addProperty("relPosX", potionHUD.getRelativePosX());
            moduleInformation.addProperty("relPosY", potionHUD.getRelativePosY());
        } else if (module instanceof Radar) {
            Radar radar = (Radar) module;
            moduleInformation.addProperty("posX", radar.getPosX());
            moduleInformation.addProperty("posY", radar.getPosY());
            moduleInformation.addProperty("relPosX", radar.getRelativePosX());
            moduleInformation.addProperty("relPosY", radar.getRelativePosY());
        } else if (module instanceof HideWindow) {
            HideWindow hw = (HideWindow) module;
            moduleInformation.addProperty("posX", hw.getPosX());
            moduleInformation.addProperty("posY", hw.getPosY());
            moduleInformation.addProperty("relPosX", hw.getRelativePosX());
            moduleInformation.addProperty("relPosY", hw.getRelativePosY());
        } else if (module instanceof FastPlace) {
            FastPlace fp = (FastPlace) module;
            moduleInformation.addProperty("posX", fp.getPosX());
            moduleInformation.addProperty("posY", fp.getPosY());
            moduleInformation.addProperty("relPosX", fp.getRelativePosX());
            moduleInformation.addProperty("relPosY", fp.getRelativePosY());
        } else if (module instanceof Scaffold) {
            Scaffold scaffold = (Scaffold) module;
            moduleInformation.addProperty("posX", scaffold.getPosX());
            moduleInformation.addProperty("posY", scaffold.getPosY());
            moduleInformation.addProperty("relPosX", scaffold.getRelativePosX());
            moduleInformation.addProperty("relPosY", scaffold.getRelativePosY());
        } else if (module instanceof BedWars) {
            BedWars bedWars = (BedWars) module;
            moduleInformation.addProperty("closestEnemyPosX", bedWars.getClosestEnemyPosX());
            moduleInformation.addProperty("closestEnemyPosY", bedWars.getClosestEnemyPosY());
            moduleInformation.addProperty("closestEnemyRelPosX", bedWars.getClosestEnemyRelativePosX());
            moduleInformation.addProperty("closestEnemyRelPosY", bedWars.getClosestEnemyRelativePosY());
            moduleInformation.addProperty("magicMilkPosX", bedWars.getMagicMilkPosX());
            moduleInformation.addProperty("magicMilkPosY", bedWars.getMagicMilkPosY());
            moduleInformation.addProperty("magicMilkRelPosX", bedWars.getMagicMilkRelativePosX());
            moduleInformation.addProperty("magicMilkRelPosY", bedWars.getMagicMilkRelativePosY());
            moduleInformation.addProperty("dragonPosX", bedWars.getDragonPosX());
            moduleInformation.addProperty("dragonPosY", bedWars.getDragonPosY());
            moduleInformation.addProperty("dragonRelPosX", bedWars.getDragonRelativePosX());
            moduleInformation.addProperty("dragonRelPosY", bedWars.getDragonRelativePosY());
            moduleInformation.addProperty("heightPosX", bedWars.getHeightPosX());
            moduleInformation.addProperty("heightPosY", bedWars.getHeightPosY());
            moduleInformation.addProperty("heightRelPosX", bedWars.getHeightRelativePosX());
            moduleInformation.addProperty("heightRelPosY", bedWars.getHeightRelativePosY());
        } else if (module instanceof SkyWars) {
            SkyWars skyWars = (SkyWars) module;
            moduleInformation.addProperty("closestEnemyPosX", skyWars.getClosestEnemyPosX());
            moduleInformation.addProperty("closestEnemyPosY", skyWars.getClosestEnemyPosY());
            moduleInformation.addProperty("closestEnemyRelPosX", skyWars.getClosestEnemyRelativePosX());
            moduleInformation.addProperty("closestEnemyRelPosY", skyWars.getClosestEnemyRelativePosY());
        } else if (module instanceof Gui) {
            for (CategoryComponent c : ClickGui.categories) {
                moduleInformation.addProperty(c.category.name(), c.x + "," + c.y + "," + c.opened);
            }
        }

        for (Setting setting : module.getSettings()) {
            if (setting != Settings.keepUnsavedChanges) {
                if (setting instanceof ButtonSetting && !((ButtonSetting) setting).isMethodButton) {
                    moduleInformation.addProperty(setting.getProfileKey(), ((ButtonSetting) setting).isToggled());
                } else if (setting instanceof SliderSetting) {
                    SliderSetting sliderSetting = (SliderSetting) setting;
                    if (sliderSetting.isString && sliderSetting.canBeDisabled && sliderSetting.getInput() == -1.0) {
                        moduleInformation.addProperty(setting.getProfileKey(), -1);
                    } else if (sliderSetting.isString) {
                        moduleInformation.addProperty(setting.getProfileKey(), sliderSetting.getSelectedOption());
                    } else {
                        moduleInformation.addProperty(setting.getProfileKey(), sliderSetting.getInput());
                    }
                } else if (setting instanceof KeySetting) {
                    moduleInformation.addProperty(setting.getProfileKey(), ((KeySetting) setting).getKey());
                } else if (setting instanceof TextSetting) {
                    moduleInformation.addProperty(setting.getProfileKey(), ((TextSetting) setting).getText());
                } else if (setting instanceof ColorSetting) {
                    ColorSetting cs = (ColorSetting) setting;
                    moduleInformation.addProperty(
                            setting.getProfileKey(),
                            cs.getRed() + "," + cs.getGreen() + "," + cs.getBlue() + "," + cs.getAlpha());
                } else if (setting instanceof BlockListSetting) {
                    moduleInformation.add(setting.getProfileKey(), ((BlockListSetting) setting).toJsonArray());
                } else if (setting instanceof StringListSetting) {
                    moduleInformation.add(setting.getProfileKey(), ((StringListSetting) setting).toJsonArray());
                }
            }
        }

        return moduleInformation;
    }

    private static JsonObject getModuleStateObject(Module module) {
        JsonObject moduleInformation = new JsonObject();
        moduleInformation.addProperty("name", module.getName());
        if (module.canBeEnabled) {
            moduleInformation.addProperty("enabled", module.isEnabled());
            moduleInformation.addProperty("hidden", module.isHidden());
            moduleInformation.addProperty("keybind", module.getKeycode());
        }

        return moduleInformation;
    }

    private static boolean shouldSaveModuleStateOnly(Module module) {
        return module instanceof Relationships;
    }

    public boolean loadProfile(String name) {
        Profile profile = this.getProfile(name);
        if (profile == null) {
            this.failedMessage("load", name);
            return false;
        }

        try {
            if (!this.saveAutomatically(Feral.currentProfile)) {
                return false;
            }

            JsonObject profileJson = readProfileJson(new File(this.directory, profile.getName() + ".json").toPath());
            this.applyProfile(profile, profileJson, false);
            this.savedSnapshot = this.captureProfile(profile);
            profile.getModule().saved = true;
            return true;
        } catch (IOException | RuntimeException e) {
            this.failedMessage("load", profile.getName());
            e.printStackTrace();
            return false;
        }
    }

    private void applyProfile(Profile profile, JsonObject profileJson, boolean restoreGuiPositions) {
        JsonArray modules = profileJson.getAsJsonArray("modules");
        if (modules == null) {
            throw new JsonParseException("Missing profile modules");
        }

        List<Module> loadableModules = this.getLoadableModules();
        Map<Module, ProfileManager.RequestedModuleState> requestedModuleStates =
                this.createDefaultRequestedModuleStates(loadableModules);
        Map<Module, JsonObject> loadedModuleData = new LinkedHashMap<>();
        boolean loadedRelationshipsState = false;
        Map<String, ProfileManager.SavedCategoryState> savedGuiCategoryState = new HashMap<>();

        for (JsonElement moduleJson : RavenProfileCompat.mergeSafeWalk(modules, this.safeWalkDefaults)) {
            JsonObject moduleInformation = moduleJson.getAsJsonObject();
            String moduleName = moduleInformation.get("name").getAsString();
            if (moduleName != null && !moduleName.isEmpty()) {
                // Renamed modules/settings in profiles from MeowerClient and older Raven bS
                moduleName = RavenProfileCompat.apply(moduleName, moduleInformation);

                Module module = ModuleManager.getModule(moduleName);
                if (module == null && moduleName.startsWith("sc-") && Feral.scriptManager != null) {
                    for (Module module1 : Feral.scriptManager.scripts.values()) {
                        if (module1.getName().equals(moduleName.substring(3))) {
                            module = module1;
                        }
                    }
                }

                if (module != null) {
                    loadedModuleData.put(module, moduleInformation);
                    if (module instanceof Relationships) {
                        loadedRelationshipsState = true;
                    }

                    ProfileManager.RequestedModuleState requestedState = requestedModuleStates.get(module);
                    if (requestedState != null) {
                        if (module.canBeEnabled() && moduleInformation.has("enabled")) {
                            requestedState.enabled =
                                    moduleInformation.get("enabled").getAsBoolean();
                        }

                        if (module.canBeEnabled() && moduleInformation.has("hidden")) {
                            requestedState.hidden =
                                    moduleInformation.get("hidden").getAsBoolean();
                        }

                        if (moduleInformation.has("keybind")) {
                            requestedState.keybind =
                                    moduleInformation.get("keybind").getAsInt();
                        }
                    }
                }
            }
        }

        RavenProfileCompat.moveHudSettings(loadedModuleData);

        if (!loadedRelationshipsState && ModuleManager.relationships != null && Feral.playerRelationsManager != null) {
            ProfileManager.RequestedModuleState relationshipsState =
                    requestedModuleStates.get(ModuleManager.relationships);
            if (relationshipsState != null) {
                relationshipsState.enabled = Feral.playerRelationsManager.isActive();
            }
        }

        for (Module module : loadableModules) {
            ProfileManager.RequestedModuleState requestedState = requestedModuleStates.get(module);
            if (requestedState != null && !requestedState.enabled && module.isEnabled()) {
                module.disable();
            }
        }

        for (Module module : loadableModules) {
            ProfileManager.RequestedModuleState requestedState = requestedModuleStates.get(module);
            if (requestedState != null) {
                module.setBind(requestedState.keybind);
                if (requestedState.hidden != null) {
                    module.setHidden(requestedState.hidden);
                }
            }
        }

        for (Entry<Module, JsonObject> entry : loadedModuleData.entrySet()) {
            Module module = entry.getKey();
            JsonObject moduleInformation = entry.getValue();
            if (module.getName().equals("HUD")) {
                if (moduleInformation.has("relPosX") && moduleInformation.has("relPosY")) {
                    HUD.setRelativePosition(
                            moduleInformation.get("relPosX").getAsFloat(),
                            moduleInformation.get("relPosY").getAsFloat());
                } else if (moduleInformation.has("posX") || moduleInformation.has("posY")) {
                    float hudX = moduleInformation.has("posX")
                            ? moduleInformation.get("posX").getAsFloat()
                            : HUD.posX;
                    float hudY = moduleInformation.has("posY")
                            ? moduleInformation.get("posY").getAsFloat()
                            : HUD.posY;
                    HUD.setAbsolutePosition(hudX, hudY);
                }
            } else if (module.getName().equals("TargetHUD")) {
                if (moduleInformation.has("posX")) {
                    int posX = moduleInformation.get("posX").getAsInt();
                    ModuleManager.targetHUD.posX = posX;
                }

                if (moduleInformation.has("posY")) {
                    int posY = moduleInformation.get("posY").getAsInt();
                    ModuleManager.targetHUD.posY = posY;
                }
            } else if (module instanceof TeamHUD) {
                if (moduleInformation.has("posX")) {
                    ((TeamHUD) module).posX = moduleInformation.get("posX").getAsInt();
                }

                if (moduleInformation.has("posY")) {
                    ((TeamHUD) module).posY = moduleInformation.get("posY").getAsInt();
                }
            } else if (module instanceof pool.party.feral.module.impl.client.Keystrokes) {
                ((pool.party.feral.module.impl.client.Keystrokes) module).loadProfileData(moduleInformation);
            } else if (module.getName().equals("Potion HUD")) {
                PotionHUD potionHUD = (PotionHUD) module;
                if (moduleInformation.has("relPosX") && moduleInformation.has("relPosY")) {
                    potionHUD.setRelativePosition(
                            moduleInformation.get("relPosX").getAsFloat(),
                            moduleInformation.get("relPosY").getAsFloat());
                } else if (moduleInformation.has("posX") || moduleInformation.has("posY")) {
                    float posX = moduleInformation.has("posX")
                            ? moduleInformation.get("posX").getAsFloat()
                            : potionHUD.getPosX();
                    float posY = moduleInformation.has("posY")
                            ? moduleInformation.get("posY").getAsFloat()
                            : potionHUD.getPosY();
                    potionHUD.setAbsolutePosition(posX, posY);
                }
            } else if (module.getName().equals("Radar")) {
                Radar radar = (Radar) module;
                if (moduleInformation.has("relPosX") && moduleInformation.has("relPosY")) {
                    radar.setRelativePosition(
                            moduleInformation.get("relPosX").getAsFloat(),
                            moduleInformation.get("relPosY").getAsFloat());
                } else if (moduleInformation.has("posX") || moduleInformation.has("posY")) {
                    float posX = moduleInformation.has("posX")
                            ? moduleInformation.get("posX").getAsFloat()
                            : radar.getPosX();
                    float posY = moduleInformation.has("posY")
                            ? moduleInformation.get("posY").getAsFloat()
                            : radar.getPosY();
                    radar.setAbsolutePosition(posX, posY);
                }
            } else if (module.getName().equals("Hide Window")) {
                HideWindow hw = (HideWindow) module;
                if (moduleInformation.has("relPosX") && moduleInformation.has("relPosY")) {
                    hw.setRelativePosition(
                            moduleInformation.get("relPosX").getAsFloat(),
                            moduleInformation.get("relPosY").getAsFloat());
                } else if (moduleInformation.has("posX") || moduleInformation.has("posY")) {
                    float posX = moduleInformation.has("posX")
                            ? moduleInformation.get("posX").getAsFloat()
                            : hw.getPosX();
                    float posY = moduleInformation.has("posY")
                            ? moduleInformation.get("posY").getAsFloat()
                            : hw.getPosY();
                    hw.setAbsolutePosition(posX, posY);
                }
            } else if (module.getName().equals("Fast Place")) {
                FastPlace fp = (FastPlace) module;
                if (moduleInformation.has("relPosX") && moduleInformation.has("relPosY")) {
                    fp.setRelativePosition(
                            moduleInformation.get("relPosX").getAsFloat(),
                            moduleInformation.get("relPosY").getAsFloat());
                } else if (moduleInformation.has("posX") || moduleInformation.has("posY")) {
                    float posX = moduleInformation.has("posX")
                            ? moduleInformation.get("posX").getAsFloat()
                            : fp.getPosX();
                    float posY = moduleInformation.has("posY")
                            ? moduleInformation.get("posY").getAsFloat()
                            : fp.getPosY();
                    fp.setAbsolutePosition(posX, posY);
                }
            } else if (module instanceof Scaffold) {
                Scaffold scaffold = (Scaffold) module;
                if (moduleInformation.has("relPosX") && moduleInformation.has("relPosY")) {
                    scaffold.setRelativePosition(
                            moduleInformation.get("relPosX").getAsFloat(),
                            moduleInformation.get("relPosY").getAsFloat());
                } else if (moduleInformation.has("posX") || moduleInformation.has("posY")) {
                    float posX = moduleInformation.has("posX")
                            ? moduleInformation.get("posX").getAsFloat()
                            : scaffold.getPosX();
                    float posY = moduleInformation.has("posY")
                            ? moduleInformation.get("posY").getAsFloat()
                            : scaffold.getPosY();
                    scaffold.setAbsolutePosition(posX, posY);
                }
            } else if (module instanceof BedWars) {
                BedWars bedWars = (BedWars) module;
                if (moduleInformation.has("closestEnemyRelPosX") && moduleInformation.has("closestEnemyRelPosY")) {
                    bedWars.setClosestEnemyRelativePosition(
                            moduleInformation.get("closestEnemyRelPosX").getAsFloat(),
                            moduleInformation.get("closestEnemyRelPosY").getAsFloat());
                } else if (moduleInformation.has("closestEnemyPosX") || moduleInformation.has("closestEnemyPosY")) {
                    float posX = moduleInformation.has("closestEnemyPosX")
                            ? moduleInformation.get("closestEnemyPosX").getAsFloat()
                            : bedWars.getClosestEnemyPosX();
                    float posY = moduleInformation.has("closestEnemyPosY")
                            ? moduleInformation.get("closestEnemyPosY").getAsFloat()
                            : bedWars.getClosestEnemyPosY();
                    bedWars.setClosestEnemyAbsolutePosition(posX, posY);
                }

                if (moduleInformation.has("heightRelPosX") && moduleInformation.has("heightRelPosY")) {
                    bedWars.setHeightRelativePosition(
                            moduleInformation.get("heightRelPosX").getAsFloat(),
                            moduleInformation.get("heightRelPosY").getAsFloat());
                } else if (moduleInformation.has("heightPosX") || moduleInformation.has("heightPosY")) {
                    float posX = moduleInformation.has("heightPosX")
                            ? moduleInformation.get("heightPosX").getAsFloat()
                            : bedWars.getHeightPosX();
                    float posY = moduleInformation.has("heightPosY")
                            ? moduleInformation.get("heightPosY").getAsFloat()
                            : bedWars.getHeightPosY();
                    bedWars.setHeightAbsolutePosition(posX, posY);
                }

                if (moduleInformation.has("magicMilkRelPosX") && moduleInformation.has("magicMilkRelPosY")) {
                    bedWars.setMagicMilkRelativePosition(
                            moduleInformation.get("magicMilkRelPosX").getAsFloat(),
                            moduleInformation.get("magicMilkRelPosY").getAsFloat());
                } else if (moduleInformation.has("magicMilkPosX") || moduleInformation.has("magicMilkPosY")) {
                    float posX = moduleInformation.has("magicMilkPosX")
                            ? moduleInformation.get("magicMilkPosX").getAsFloat()
                            : bedWars.getMagicMilkPosX();
                    float posY = moduleInformation.has("magicMilkPosY")
                            ? moduleInformation.get("magicMilkPosY").getAsFloat()
                            : bedWars.getMagicMilkPosY();
                    bedWars.setMagicMilkAbsolutePosition(posX, posY);
                }

                if (moduleInformation.has("dragonRelPosX") && moduleInformation.has("dragonRelPosY")) {
                    bedWars.setDragonRelativePosition(
                            moduleInformation.get("dragonRelPosX").getAsFloat(),
                            moduleInformation.get("dragonRelPosY").getAsFloat());
                } else if (moduleInformation.has("dragonPosX") || moduleInformation.has("dragonPosY")) {
                    float posX = moduleInformation.has("dragonPosX")
                            ? moduleInformation.get("dragonPosX").getAsFloat()
                            : bedWars.getDragonPosX();
                    float posY = moduleInformation.has("dragonPosY")
                            ? moduleInformation.get("dragonPosY").getAsFloat()
                            : bedWars.getDragonPosY();
                    bedWars.setDragonAbsolutePosition(posX, posY);
                }
            } else if (module instanceof SkyWars) {
                SkyWars skyWars = (SkyWars) module;
                if (moduleInformation.has("closestEnemyRelPosX") && moduleInformation.has("closestEnemyRelPosY")) {
                    skyWars.setClosestEnemyRelativePosition(
                            moduleInformation.get("closestEnemyRelPosX").getAsFloat(),
                            moduleInformation.get("closestEnemyRelPosY").getAsFloat());
                } else if (moduleInformation.has("closestEnemyPosX") || moduleInformation.has("closestEnemyPosY")) {
                    float posX = moduleInformation.has("closestEnemyPosX")
                            ? moduleInformation.get("closestEnemyPosX").getAsFloat()
                            : skyWars.getClosestEnemyPosX();
                    float posY = moduleInformation.has("closestEnemyPosY")
                            ? moduleInformation.get("closestEnemyPosY").getAsFloat()
                            : skyWars.getClosestEnemyPosY();
                    skyWars.setClosestEnemyAbsolutePosition(posX, posY);
                }
            } else if (module.getName().equals("Gui")) {
                for (Entry<String, JsonElement> setting : moduleInformation.entrySet()) {
                    String settingName = setting.getKey();
                    if (Module.categoriesString.contains(settingName)) {
                        String element = setting.getValue().getAsString();
                        String[] statesStr = element.split(",");
                        float posX = Float.parseFloat(statesStr[0]);
                        float posY = Float.parseFloat(statesStr[1]);
                        boolean opened = statesStr.length > 2 && Boolean.parseBoolean(statesStr[2]);
                        savedGuiCategoryState.put(
                                settingName, new ProfileManager.SavedCategoryState(posX, posY, opened));
                    }
                }
            }

            for (Setting setting : module.getSettings()) {
                if (setting != Settings.keepUnsavedChanges) {
                    setting.loadProfile(moduleInformation);
                }
            }
        }

        for (Module module : loadableModules) {
            ProfileManager.RequestedModuleState requestedState = requestedModuleStates.get(module);
            if (requestedState != null && requestedState.enabled && !module.isEnabled()) {
                module.enable();
            }
        }

        Feral.currentProfile = profile;
        boolean loadGuiPositions = restoreGuiPositions || Gui.loadGuiPositions.isToggled();
        Feral.clickGui.refreshAfterProfileLoad();
        if (loadGuiPositions) {
            for (CategoryComponent c : ClickGui.categories) {
                ProfileManager.SavedCategoryState state = savedGuiCategoryState.get(c.category.name());
                if (state != null) {
                    c.applySavedState(state.x, state.y, state.opened, true);
                }
            }
        }

        ForgeEvents.MinecraftForge.EVENT_BUS.post(new PostProfileLoadEvent(Feral.currentProfile.getName()));
    }

    private List<Module> getLoadableModules() {
        List<Module> loadableModules = new ArrayList<>(Feral.getModuleManager().getModules());
        if (Feral.scriptManager != null && Feral.scriptManager.scripts != null) {
            loadableModules.addAll(Feral.scriptManager.scripts.values());
        }

        return loadableModules;
    }

    private Map<Module, ProfileManager.RequestedModuleState> createDefaultRequestedModuleStates(List<Module> modules) {
        Map<Module, ProfileManager.RequestedModuleState> requestedModuleStates = new HashMap<>();

        for (Module module : modules) {
            if (module.canBeEnabled() || module.canBeBound()) {
                requestedModuleStates.put(
                        module,
                        new ProfileManager.RequestedModuleState(false, module instanceof Gui ? Gui.DEFAULT_KEY : 0));
            }
        }

        return requestedModuleStates;
    }

    public boolean deleteProfile(String name) {
        Profile removedProfile = this.getProfile(name);
        String profileName = removedProfile != null ? removedProfile.getName() : this.normalizeProfileName(name);
        File profileFile = new File(this.directory, profileName + ".json");
        if (profileFile.exists() && !profileFile.delete() && profileFile.exists()) {
            return false;
        }

        boolean wasCurrentProfile = removedProfile != null && Feral.currentProfile == removedProfile;
        if (this.isDefaultProfile(profileName)) {
            this.removeDefaultProfile();
        }

        if (removedProfile != null) {
            this.profiles.remove(removedProfile);
        }

        if (wasCurrentProfile) {
            Feral.currentProfile = null;
        }

        if (this.profiles.isEmpty()) {
            Profile fallbackProfile = this.createProfile("default", 0);
            if (fallbackProfile == null) {
                return false;
            }
        } else {
            this.refreshProfileModules();
            if (wasCurrentProfile) {
                Profile fallbackProfile = this.getDefaultOrFirstProfile();
                if (fallbackProfile != null) {
                    this.loadProfile(fallbackProfile.getName());
                }
            }
        }

        return removedProfile != null;
    }

    public void initializeProfiles() {
        this.refreshProfiles(true);
        if (!this.restoreDraft()) {
            this.loadInitialProfile();
        }
    }

    private boolean restoreDraft() {
        if (Settings.keepUnsavedChanges.isToggled() && Files.isRegularFile(this.draftFile)) {
            try {
                JsonObject snapshot = readProfileJson(this.draftFile);
                Profile profile = this.getProfile(snapshot.get("profile").getAsString());
                if (profile == null) {
                    return false;
                }

                int keybind = snapshot.get("keybind").getAsInt();
                this.applyProfile(profile, snapshot, true);
                profile.getModule().setBind(keybind);
                profile.getModule().saved = false;
                return true;
            } catch (IOException | RuntimeException e) {
                e.printStackTrace();
                return false;
            }
        } else {
            return false;
        }
    }

    public void reloadAfterJoiningWorld() {
        Profile profile = Feral.currentProfile;
        JsonObject snapshot = profile == null
                        || this.savedSnapshot != null
                                && !Settings.keepUnsavedChanges.isToggled()
                                && !profile.getModule().autoSave.isToggled()
                ? null
                : this.captureProfile(profile);
        Feral.scriptManager.loadScripts();
        if (snapshot == null) {
            this.loadProfiles(false);
        } else {
            this.applyProfile(profile, snapshot, true);
        }
    }

    public void loadProfiles(boolean sendMessage) {
        if (this.saveAutomatically(Feral.currentProfile)) {
            this.refreshProfiles(sendMessage);
            Profile defaultProfile = this.getDefaultProfile();
            if (defaultProfile != null) {
                this.loadProfile(defaultProfile.getName());
            }
        }
    }

    private void refreshProfiles(boolean sendMessage) {
        String currentProfileName = Feral.currentProfile != null ? Feral.currentProfile.getName() : null;
        boolean currentProfileSaved = Feral.currentProfile == null || Feral.currentProfile.getModule().saved;
        this.profiles.clear();
        if (!this.directory.exists() && !this.directory.mkdirs()) {
            Utils.sendMessage("&cFailed to load profiles.");
        } else {
            List<File> profileFiles = this.getProfileFiles();
            if (profileFiles.isEmpty()) {
                this.saveProfile(new Profile("default", 0));
                profileFiles = this.getProfileFiles();
            }

            for (File file : profileFiles) {
                try {
                    JsonObject profileJson = readProfileJson(file.toPath());
                    String profileName =
                            file.getName().substring(0, file.getName().length() - ".json".length());
                    if (profileJson == null) {
                        this.failedMessage("load", profileName);
                        return;
                    }

                    int keybind = 0;
                    if (profileJson.has("keybind")) {
                        keybind = profileJson.get("keybind").getAsInt();
                    }

                    Profile profile = new Profile(profileName, keybind);
                    JsonElement autoSave = profileJson.get("autoSave");
                    profile.getModule()
                            .autoSave
                            .setEnabled(autoSave != null && autoSave.isJsonPrimitive() && autoSave.getAsBoolean());
                    this.profiles.add(profile);
                } catch (Exception e) {
                    Utils.sendMessage("&cFailed to load profiles.");
                    e.printStackTrace();
                }
            }

            if (currentProfileName != null) {
                Feral.currentProfile = this.getProfile(currentProfileName);
                if (Feral.currentProfile != null) {
                    Feral.currentProfile.getModule().saved = currentProfileSaved;
                }
            }

            this.refreshProfileModules();
            if (sendMessage) {
                Utils.sendMessage("&b" + profileFiles.size() + " &7profiles loaded.");
            }
        }
    }

    public List<File> getProfileFiles() {
        List<File> profileFiles = new ArrayList<>();
        if (this.directory.exists()) {
            File[] files = this.directory.listFiles();

            for (File file : files) {
                if (file.isFile() && file.getName().endsWith(".json")) {
                    profileFiles.add(file);
                }
            }
        }

        return profileFiles;
    }

    public Profile getProfile(String name) {
        for (Profile profile : this.profiles) {
            if (profile.getName().equalsIgnoreCase(name)) {
                return profile;
            }
        }

        return null;
    }

    public void loadInitialProfile() {
        Profile defaultProfile = this.getDefaultProfile();
        if (defaultProfile != null) {
            this.loadProfile(defaultProfile.getName());
        } else {
            Feral.currentProfile = null;
        }
    }

    public void failedMessage(String reason, String name) {
        Utils.sendMessage("&cFailed to " + reason + ": &b" + name);
    }

    public boolean renameProfile(Profile profile, String requestedName) {
        if (profile == null) {
            Utils.sendMessage("&cFailed to rename profile.");
            return false;
        }

        String oldName = profile.getName();
        String newName = this.normalizeProfileName(requestedName);
        String validationError = this.validateProfileName(newName, oldName);
        if (validationError != null) {
            Utils.sendMessage("&c" + validationError);
            return false;
        }

        if (oldName.equals(newName)) {
            profile.setName(newName);
            return true;
        }

        File oldFile = new File(this.directory, oldName + ".json");
        File newFile = new File(this.directory, newName + ".json");
        if (!oldFile.exists()) {
            this.failedMessage("rename", oldName);
            return false;
        }

        boolean wasDefault = this.isDefaultProfile(oldName);

        try {
            Files.move(oldFile.toPath(), newFile.toPath());
            profile.setName(newName);
            if (wasDefault) {
                this.setDefaultProfile(newName);
            }

            return true;
        } catch (Exception e) {
            this.failedMessage("rename", oldName);
            e.printStackTrace();
            return false;
        }
    }

    private void refreshProfileModules() {
        if (Feral.clickGui != null && ClickGui.categories != null) {
            for (CategoryComponent categoryComponent : ClickGui.categories) {
                if (categoryComponent.category == Module.category.profiles) {
                    categoryComponent.reloadModules(true);
                    break;
                }
            }
        }
    }

    private Profile getDefaultOrFirstProfile() {
        Profile defaultProfile = this.getDefaultProfile();
        if (defaultProfile != null) {
            return defaultProfile;
        } else {
            Profile fallback = this.getProfile("default");
            if (fallback != null) {
                return fallback;
            } else {
                return this.profiles.isEmpty() ? null : this.profiles.get(0);
            }
        }
    }

    public String getDefaultProfileName() {
        return this.retrieveSetting("default-profile");
    }

    public Profile getDefaultProfile() {
        String defaultName = this.getDefaultProfileName();
        return defaultName != null && !defaultName.isEmpty() ? this.getProfile(defaultName) : null;
    }

    public boolean isDefaultProfile(Profile profile) {
        return profile != null && this.isDefaultProfile(profile.getName());
    }

    public boolean isDefaultProfile(String name) {
        if (name != null && !name.isEmpty()) {
            String defaultName = this.getDefaultProfileName();
            return defaultName != null && defaultName.equalsIgnoreCase(name);
        } else {
            return false;
        }
    }

    public void setDefaultProfile(Profile profile) {
        if (profile != null) {
            this.setDefaultProfile(profile.getName());
        }
    }

    public void setDefaultProfile(String profileName) {
        if (profileName != null && !profileName.isEmpty()) {
            this.setSetting("default-profile", profileName);
        }
    }

    public void removeDefaultProfile() {
        this.setSetting("default-profile", null);
    }

    private void ensureConfigFileExists() throws IOException {
        Path configPath = Paths.get(CONFIG_DIR);
        if (Files.notExists(configPath)) {
            Files.createDirectories(configPath.getParent());
            Files.createFile(configPath);
        }
    }

    private boolean setSetting(String key, String value) {
        if (key != null && !key.isEmpty()) {
            key = key.replace(":", "");
            String entry = key + ": " + (value == null ? "" : value);

            try {
                this.ensureConfigFileExists();
                Path configPath = new File(CONFIG_DIR).toPath();
                List<String> lines = new ArrayList<>(Files.readAllLines(configPath));
                boolean keyExists = false;

                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (line.startsWith(key + ": ")) {
                        if (value != null && !value.isEmpty()) {
                            lines.set(i, entry);
                        } else {
                            lines.remove(i);
                        }

                        keyExists = true;
                        break;
                    }
                }

                if (!keyExists && value != null && !value.isEmpty()) {
                    lines.add(entry);
                }

                Files.write(configPath, lines);
                return true;
            } catch (IOException ex) {
                return false;
            }
        } else {
            return false;
        }
    }

    private String retrieveSetting(String key) {
        try {
            this.ensureConfigFileExists();
            Path configPath = new File(CONFIG_DIR).toPath();

            for (String line : Files.readAllLines(configPath)) {
                if (line.startsWith(key + ": ")) {
                    return line.substring((key + ": ").length());
                }
            }
        } catch (IOException var6) {
        }

        return null;
    }

    private String validateProfileName(String profileName, String currentName) {
        if (profileName.isEmpty()) {
            return "Profile name cannot be empty.";
        }

        if (!profileName.endsWith(".") && !profileName.endsWith(" ")) {
            for (char c : profileName.toCharArray()) {
                if (c < ' ' || this.containsInvalidProfileChar(c)) {
                    return "Profile name contains invalid characters.";
                }
            }

            for (Profile profile : this.profiles) {
                if (profile.getName().equalsIgnoreCase(profileName)
                        && (currentName == null || !profile.getName().equalsIgnoreCase(currentName))) {
                    return "Profile already exists: " + profileName;
                }
            }

            return null;
        } else {
            return "Profile name cannot end with a space or period.";
        }
    }

    private boolean containsInvalidProfileChar(char c) {
        for (char invalidChar : INVALID_PROFILE_NAME_CHARS) {
            if (invalidChar == c) {
                return true;
            }
        }

        return false;
    }

    private String normalizeProfileName(String name) {
        return name == null ? "" : name.trim();
    }

    private static final class RequestedModuleState {
        boolean enabled;
        int keybind;
        Boolean hidden;

        RequestedModuleState(boolean enabled, int keybind) {
            this.enabled = enabled;
            this.keybind = keybind;
        }
    }

    private static final class SavedCategoryState {
        final float x;
        final float y;
        final boolean opened;

        SavedCategoryState(float x, float y, boolean opened) {
            this.x = x;
            this.y = y;
            this.opened = opened;
        }
    }
}
