package pool.party.feral.module.setting;

import com.google.gson.JsonObject;
import pool.party.feral.clickgui.ClickGui;
import pool.party.feral.clickgui.components.impl.CategoryComponent;
import pool.party.feral.clickgui.components.impl.ModuleComponent;
import pool.party.feral.module.Module;

public abstract class Setting {
    public String name;
    public boolean visible = true;

    public Setting(String name) {
        this.name = name;
    }

    public void setVisible(boolean visible, Module module) {
        if (visible != this.visible) {
            this.visible = visible;
            reloadModuleRows(module);
        }
    }

    public static void reloadModuleRows(Module module) {
        if (ClickGui.categories == null) {
            return;
        }
        for (CategoryComponent categoryComponent : ClickGui.categories) {
            if (categoryComponent.category == module.moduleCategory()) {
                for (ModuleComponent moduleComponent : categoryComponent.modules) {
                    if (moduleComponent.mod.getName().equals(module.getName())) {
                        moduleComponent.reloadSettings();
                        return;
                    }
                }
            }
        }
    }

    public String getName() {
        return this.name;
    }

    public String getProfileKey() {
        return this.name;
    }

    public abstract void loadProfile(JsonObject var1);
}
