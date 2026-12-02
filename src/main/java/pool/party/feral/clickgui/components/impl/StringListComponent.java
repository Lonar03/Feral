package pool.party.feral.clickgui.components.impl;

import java.util.List;
import pool.party.feral.module.setting.impl.StringListSetting;
import pool.party.feral.utility.RenderUtils;

public class StringListComponent extends AbstractEntryListComponent<String> {
    private final StringListSetting setting;

    public StringListComponent(StringListSetting setting, ModuleComponent moduleComponent, float o) {
        super(moduleComponent, o, setting.getPlaceholder(), setting.getMaxLength());
        this.setting = setting;
    }

    @Override
    protected String getSettingName() {
        return this.setting.getName();
    }

    @Override
    protected List<String> getEntries() {
        return this.setting.getEntries();
    }

    @Override
    protected boolean addEntry(String typed) {
        return this.setting.addEntry(typed);
    }

    @Override
    protected void removeEntry(String entry) {
        this.setting.removeEntry(entry);
    }

    @Override
    protected void renderEntryRow(String entry, float left, float right, float rowTop, int bgColor) {
        RenderUtils.drawRect(left, rowTop, right, rowTop + ROW_HEIGHT - 1.0F, bgColor);
        drawScaledText(entry, left + 4f, centeredScaledTextY(rowTop, 11f, 0.56f), -3355444, 0.56f, right - 11f);
        drawCloseIcon(right, rowTop);
    }

    @Override
    public boolean isBaseVisible() {
        return this.setting.visible;
    }

    @Override
    public String getGroupName() {
        return this.setting.group != null ? this.setting.group.getName() : "";
    }
}
