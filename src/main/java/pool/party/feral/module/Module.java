package pool.party.feral.module;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import pool.party.feral.Feral;
import pool.party.feral.helper.MouseHelper;
import pool.party.feral.module.impl.client.Gui;
import pool.party.feral.module.impl.combat.AntiKnockback;
import pool.party.feral.module.setting.Setting;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.module.setting.impl.SliderSetting;
import pool.party.feral.platform.ornithe.ForgeEvents;
import pool.party.feral.script.Script;
import pool.party.feral.utility.Utils;

public class Module {
    protected ArrayList<Setting> settings;
    private String moduleName;
    private Module.category moduleCategory;
    private volatile boolean enabled;
    private int keycode;
    protected static Minecraft mc;
    private boolean isToggled = false;
    public boolean canBeEnabled = true;
    public boolean ignoreOnSave = false;
    public boolean hidden = false;
    public Script script = null;
    public boolean closetModule = false;
    public boolean liteModule = false;
    public boolean alwaysOn = false;
    public String lastInfo;
    public static boolean sort;
    public static List<String> categoriesString = new ArrayList<>();

    public Module(String moduleName, Module.category moduleCategory, int keycode) {
        this.moduleName = moduleName;
        this.moduleCategory = moduleCategory;
        this.keycode = keycode;
        this.enabled = false;
        mc = Minecraft.getInstance();
        this.settings = new ArrayList<>();
    }

    public static Module getModule(Class<? extends Module> a) {
        return ModuleManager.getModule(a);
    }

    public Module(String name, Module.category moduleCategory) {
        this.moduleName = name;
        this.moduleCategory = moduleCategory;
        this.keycode = 0;
        this.enabled = false;
        mc = Minecraft.getInstance();
        this.settings = new ArrayList<>();
    }

    public Module(Script script) {
        this.enabled = false;
        this.moduleName = script.name;
        this.script = script;
        this.keycode = 0;
        this.moduleCategory = Module.category.scripts;
        this.settings = new ArrayList<>();
    }

    public void onKeyBind() {
        if (this.keycode != 0) {
            try {
                if (this.isToggled
                        || (this.keycode >= 1000
                                ? (this.keycode != 1069 && this.keycode != 1070
                                        ? !Mouse.isButtonDown(this.keycode - 1000)
                                        : !MouseHelper.isScrollDown(this.keycode))
                                : !Keyboard.isKeyDown(this.keycode))) {
                    if (this.keycode >= 1000
                            ? (this.keycode != 1069 && this.keycode != 1070
                                    ? !Mouse.isButtonDown(this.keycode - 1000)
                                    : !MouseHelper.isScrollDown(this.keycode))
                            : !Keyboard.isKeyDown(this.keycode)) {
                        this.isToggled = false;
                    }
                } else {
                    this.onBindPressed();
                    this.isToggled = true;
                }
            } catch (Exception e) {
                e.printStackTrace();
                Utils.sendMessage("&cFailed to check keybinding. Setting to none");
                this.keycode = 0;
            }
        }
    }

    public void syncKeyBindState() {
        if (this.keycode != 0) {
            try {
                this.isToggled = this.keycode >= 1000
                        ? (this.keycode != 1069 && this.keycode != 1070
                                ? Mouse.isButtonDown(this.keycode - 1000)
                                : MouseHelper.isScrollDown(this.keycode))
                        : Keyboard.isKeyDown(this.keycode);
            } catch (Exception e) {
                e.printStackTrace();
                Utils.sendMessage("&cFailed to check keybinding. Setting to none");
                this.keycode = 0;
                this.isToggled = false;
            }
        }
    }

    public boolean canBeEnabled() {
        return this.script != null && this.script.error ? false : this.canBeEnabled;
    }

    public boolean canBeBound() {
        return this.canBeEnabled();
    }

    protected void onBindPressed() {
        this.toggle();
    }

    public boolean isHidden() {
        return this.hidden;
    }

    public void setHidden(boolean hidden) {
        this.hidden = hidden;
    }

    public void enable() {
        if (this.canBeEnabled() && !this.isEnabled()) {
            this.setEnabled(true);
            ModuleManager.organizedModules.add(this);
            if (ModuleManager.hud != null && ModuleManager.hud.isEnabled()) {
                ModuleManager.sort();
            }

            if (this.script != null) {
                Feral.scriptManager.onEnable(this.script);
            } else {
                if (!this.alwaysOn) {
                    ForgeEvents.MinecraftForge.EVENT_BUS.register(this);
                }

                this.onEnable();
            }
        }
    }

    public void disable() {
        if (this.isEnabled()) {
            this.setEnabled(false);
            ModuleManager.organizedModules.remove(this);
            if (this.script != null) {
                Feral.scriptManager.onDisable(this.script);
            } else {
                if (!this.alwaysOn) {
                    ForgeEvents.MinecraftForge.EVENT_BUS.unregister(this);
                }

                this.onDisable();
            }
        }
    }

    public String getInfo() {
        if (this.script != null) {
            String suffix = this.script.getString("getSuffix");
            return suffix == null ? "" : suffix;
        } else {
            return "";
        }
    }

    public String getInfoUpdate() {
        String info = this.getInfo();
        if (!info.equals(this.lastInfo)) {
            sort = true;
        }

        this.lastInfo = info;
        return info;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getName() {
        return this.moduleName;
    }

    public String getNameInHud() {
        return this instanceof AntiKnockback ? "Velocity" : this.moduleName;
    }

    public ArrayList<Setting> getSettings() {
        return this.settings;
    }

    public void registerSetting(Setting Setting) {
        this.settings.add(Setting);
    }

    public Module.category moduleCategory() {
        return this.moduleCategory;
    }

    public boolean isEnabled() {
        return this.enabled;
    }

    public void onEnable() {}

    public void onDisable() {}

    public void toggle() {
        if (this.isEnabled()) {
            this.disable();
        } else {
            this.enable();
        }

        if (Feral.currentProfile != null && !(this instanceof Gui)) {
            Feral.currentProfile.getModule().saved = false;
        }
    }

    public void onUpdate() {}

    public void guiUpdate() {}

    public void guiButtonToggled(ButtonSetting b) {}

    public void onSlide(SliderSetting setting) {}

    public int getKeycode() {
        return this.keycode;
    }

    public void setBind(int keybind) {
        this.keycode = keybind;
    }

    static {
        for (Module.category cat : Module.category.values()) {
            categoriesString.add(cat.name());
        }
    }

    public enum category {
        combat,
        movement,
        player,
        world,
        network,
        render,
        minigames,
        other,
        zombies,
        client,
        profiles,
        scripts;
    }
}
