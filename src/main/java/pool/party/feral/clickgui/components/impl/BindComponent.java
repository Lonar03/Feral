package pool.party.feral.clickgui.components.impl;

import org.lwjgl.input.Keyboard;
import org.lwjgl.opengl.GL11;
import pool.party.feral.Feral;
import pool.party.feral.clickgui.components.Component;
import pool.party.feral.module.Module;
import pool.party.feral.module.impl.client.Dial;
import pool.party.feral.module.impl.client.Gui;
import pool.party.feral.module.setting.impl.KeySetting;
import pool.party.feral.utility.RenderUtils.GuiMask;
import pool.party.feral.utility.Theme;
import pool.party.feral.utility.font.FeralFontRenderer;

public class BindComponent extends Component {
    private static final int EYE_ICON_PADDING = 2;
    public boolean isBinding;
    public ModuleComponent moduleComponent;
    public float o;
    public float x;
    private float y;
    public KeySetting keySetting;
    public float xOffset;

    public BindComponent(ModuleComponent moduleComponent, float o) {
        this.moduleComponent = moduleComponent;
        this.x = moduleComponent.categoryComponent.getX() + moduleComponent.categoryComponent.getWidth();
        this.y = moduleComponent.categoryComponent.getY() + moduleComponent.yPos;
        this.o = o;
    }

    public BindComponent(ModuleComponent moduleComponent, KeySetting keySetting, float o) {
        this.moduleComponent = moduleComponent;
        this.x = moduleComponent.categoryComponent.getX() + moduleComponent.categoryComponent.getWidth();
        this.y = moduleComponent.categoryComponent.getY() + moduleComponent.yPos;
        this.keySetting = keySetting;
        this.o = o;
    }

    @Override
    public void updateHeight(float n) {
        this.o = n;
    }

    @Override
    public float getOffset() {
        return this.o;
    }

    @Override
    public boolean isBaseVisible() {
        return this.keySetting == null || this.keySetting.visible;
    }

    @Override
    public void render() {
        FeralFontRenderer renderer = Gui.getClickGuiSettingFontRenderer();
        if (this.keySetting != null && Dial.isLinked(this.moduleComponent.mod, this.keySetting)) {
            ModuleComponent.drawDialMark(
                    this.moduleComponent.categoryComponent.getX() + 0.5F + this.xOffset / 2.0F,
                    this.moduleComponent.categoryComponent.getY() + this.o + 7.0F);
        }
        GL11.glPushMatrix();
        GL11.glScaled(0.5, 0.5, 0.5);
        if (this.keySetting == null) {
            this.drawString(
                    renderer,
                    !this.moduleComponent.mod.canBeBound() && this.moduleComponent.mod.script == null
                            ? "Module cannot be bound."
                            : (this.isBinding
                                    ? "Press a key..."
                                    : "Current bind: '§e" + this.getKeyAsStr(false) + "§r'"));
        } else {
            renderer.drawString(
                    this.fitBindText(renderer, this.getBindDisplayString()),
                    (this.moduleComponent.categoryComponent.getX() + 4.0F) * 2.0F + this.xOffset,
                    (this.moduleComponent.categoryComponent.getY() + this.o + (this.keySetting == null ? 3 : 4)) * 2.0F,
                    Theme.getGradient(Theme.DESCRIPTOR[0], Theme.DESCRIPTOR[1], 0.0),
                    true);
        }

        GL11.glPopMatrix();
        if (this.keySetting == null
                && this.moduleComponent.mod.canBeEnabled()
                && this.moduleComponent.mod.moduleCategory() != Module.category.profiles) {
            int iconSize = this.getEyeIconSize();
            float iconX = this.getEyeIconX(iconSize);
            float textHeight = Gui.getClickGuiSettingFontRenderer().getFontHeight() * 0.5F;
            float iconY = this.getRenderTextY() + (textHeight - iconSize) / 2.0F;
            int themeColor = !this.moduleComponent.mod.hidden
                    ? Theme.getGradient(Theme.DESCRIPTOR[0], Theme.DESCRIPTOR[1], 0.0)
                    : Theme.getGradient(Theme.HIDDEN_BIND[0], Theme.HIDDEN_BIND[1], 0.0);
            (this.moduleComponent.mod.isHidden() ? GuiMask.EYE_OFF : GuiMask.EYE)
                    .draw(iconX, iconY, iconSize, themeColor);
        }
    }

    @Override
    public void drawScreen(int x, int y) {
        this.y = this.moduleComponent.categoryComponent.getModuleY() + this.o;
        this.x = this.moduleComponent.categoryComponent.getX();
    }

    @Override
    public boolean onClick(int x, int y, int button) {
        if (this.overSetting(x, y) && this.moduleComponent.isOpened && this.moduleComponent.isVisible(this)) {
            if (button == 0
                    && this.moduleComponent.mod.canBeEnabled()
                    && this.moduleComponent.mod.moduleCategory() != Module.category.profiles
                    && this.overEyeIcon(x, y)) {
                this.moduleComponent.mod.setHidden(!this.moduleComponent.mod.isHidden());
                if (Feral.currentProfile != null) {
                    Feral.currentProfile.getModule().saved = false;
                }

                return true;
            } else {
                // Right or middle click on a key setting: a Dial slice that presses it for one tick
                if (this.keySetting != null && !this.isBinding && (button == 1 || button == 2)) {
                    Dial.toggleLink(this.moduleComponent.mod, this.keySetting);
                    return true;
                }
                if (this.moduleComponent.mod.canBeBound() && button == 0 && this.overBindText(x, y)) {
                    this.isBinding = !this.isBinding;
                    return true;
                }

                if (button > 1 && this.isBinding) {
                    if (this.keySetting != null) {
                        this.keySetting.setKey(button + 1000);
                    } else {
                        this.moduleComponent.mod.setBind(button + 1000);
                    }

                    if (Feral.currentProfile != null) {
                        Feral.currentProfile.getModule().saved = false;
                    }

                    this.isBinding = false;
                    return true;
                } else {
                    return false;
                }
            }
        } else {
            return false;
        }
    }

    private boolean overEyeIcon(int x, int y) {
        int iconSize = this.getEyeIconSize();
        float iconX = this.getEyeIconX(iconSize);
        float iconY = this.getEyeIconY(iconSize);
        return x >= iconX && x < iconX + iconSize && y >= iconY && y < iconY + iconSize;
    }

    private float getBindTextX() {
        return this.moduleComponent.categoryComponent.getX() + 4.0F + this.xOffset * 0.5F;
    }

    private float getBindTextY() {
        return this.moduleComponent.categoryComponent.getModuleY() + this.o + (this.keySetting == null ? 3.0F : 4.0F);
    }

    private float getRenderTextY() {
        return this.moduleComponent.categoryComponent.getY() + this.o + (this.keySetting == null ? 3.0F : 4.0F);
    }

    private String getBindDisplayString() {
        if (this.keySetting != null) {
            return this.isBinding
                    ? "Press a key..."
                    : this.keySetting.getName() + ": '§e" + this.getKeyAsStr(true) + "§r'";
        } else {
            return !this.moduleComponent.mod.canBeBound() && this.moduleComponent.mod.script == null
                    ? "Module cannot be bound."
                    : (this.isBinding ? "Press a key..." : "Current bind: '§e" + this.getKeyAsStr(false) + "§r'");
        }
    }

    private boolean overBindText(int mouseX, int mouseY) {
        String text = this.getBindDisplayString();
        FeralFontRenderer renderer = Gui.getClickGuiSettingFontRenderer();
        float left = this.getBindTextX();
        float top = this.getBindTextY();
        float width = renderer.getStringWidth(this.fitBindText(renderer, text)) * 0.5F;
        float height = renderer.getFontHeight() * 0.5F;
        return mouseX >= left && mouseX < left + width && mouseY >= top && mouseY < top + height;
    }

    private int getEyeIconSize() {
        int fontH = Math.round(Gui.getClickGuiSettingFontRenderer().getFontHeight() * 0.5F);
        return Math.max(6, fontH - 1);
    }

    private String fitBindText(FeralFontRenderer renderer, String text) {
        float inset = this.keySetting == null ? this.getEyeIconSize() + 6f : 4f;
        return renderer.fit(text, (this.moduleComponent.categoryComponent.getWidth() - 4f - inset) * 2f - this.xOffset);
    }

    private float getEyeIconX(int iconSize) {
        return this.moduleComponent.categoryComponent.getX()
                + this.moduleComponent.categoryComponent.getWidth()
                - iconSize
                - 2.0F;
    }

    private float getEyeIconY(int iconSize) {
        float textY = this.getBindTextY();
        float textHeight = Gui.getClickGuiSettingFontRenderer().getFontHeight() * 0.5F;
        return textY + (textHeight - iconSize) / 2.0F;
    }

    @Override
    public void onScroll(int scroll) {
        if (this.isBinding && scroll != 0) {
            if (this.keySetting != null) {
                this.keySetting.setKey(scroll > 0 ? 1069 : 1070);
            } else {
                this.moduleComponent.mod.setBind(scroll > 0 ? 1069 : 1070);
            }

            if (Feral.currentProfile != null) {
                Feral.currentProfile.getModule().saved = false;
            }

            this.isBinding = false;
        }
    }

    @Override
    public void keyTyped(char t, int keybind) {
        if (this.isBinding) {
            if (keybind != 11 && keybind != 1) {
                if (this.keySetting != null) {
                    this.keySetting.setKey(keybind);
                } else {
                    this.moduleComponent.mod.setBind(keybind);
                }
            } else if (this.moduleComponent.mod instanceof Gui) {
                this.moduleComponent.mod.setBind(Gui.DEFAULT_KEY);
            } else if (this.keySetting != null) {
                this.keySetting.setKey(0);
            } else {
                this.moduleComponent.mod.setBind(0);
            }

            if (Feral.currentProfile != null) {
                Feral.currentProfile.getModule().saved = false;
            }

            this.isBinding = false;
        }
    }

    public boolean overSetting(int mouseX, int mouseY) {
        float rowX = this.moduleComponent.categoryComponent.getX();
        float rowY = this.moduleComponent.categoryComponent.getModuleY() + this.o;
        float rowW = this.moduleComponent.categoryComponent.getWidth();
        return mouseX > rowX && mouseX < rowX + rowW && mouseY > rowY - 1.0F && mouseY < rowY + 12.0F;
    }

    public String getKeyAsStr(boolean isKey) {
        int key = isKey ? this.keySetting.getKey() : this.moduleComponent.mod.getKeycode();
        return key >= 1000
                ? (key != 1069 && key != 1070 ? "M" + (key - 1000) : this.getScroll(key))
                : Keyboard.getKeyName(key);
    }

    public String getScroll(int key) {
        if (key == 1069) {
            return "MScrollUp";
        } else {
            return key == 1070 ? "MScrollDown" : "&cERROR";
        }
    }

    @Override
    public float getHeightF() {
        return this.keySetting != null ? 0.0F : 16.0F;
    }

    @Override
    public int getHeight() {
        return Math.round(this.getHeightF());
    }

    private void drawString(FeralFontRenderer renderer, String s) {
        renderer.drawString(
                this.fitBindText(renderer, s),
                (this.moduleComponent.categoryComponent.getX() + 4.0F) * 2.0F + this.xOffset,
                (this.moduleComponent.categoryComponent.getY() + this.o + (this.keySetting == null ? 3 : 4)) * 2.0F,
                Theme.getGradient(Theme.DESCRIPTOR[0], Theme.DESCRIPTOR[1], 0.0),
                true);
    }

    @Override
    public void onGuiClosed() {
        this.isBinding = false;
    }
}
