package pool.party.feral.clickgui.components.impl;

import java.awt.Color;
import org.lwjgl.opengl.GL11;
import pool.party.feral.Feral;
import pool.party.feral.clickgui.components.Component;
import pool.party.feral.module.Module;
import pool.party.feral.module.impl.client.Dial;
import pool.party.feral.module.impl.client.Gui;
import pool.party.feral.module.impl.client.Settings;
import pool.party.feral.module.setting.impl.ButtonSetting;
import pool.party.feral.utility.font.FeralFontRenderer;

public class ButtonComponent extends Component {
    private static final int ENABLED_COLOR = new Color(20, 255, 0).getRGB();
    private Module mod;
    public ButtonSetting buttonSetting;
    private ModuleComponent moduleComponent;
    public float o;
    public float x;
    private float y;
    public float xOffset;

    public ButtonComponent(Module mod, ButtonSetting op, ModuleComponent b, float o) {
        this.mod = mod;
        this.buttonSetting = op;
        this.moduleComponent = b;
        this.x = b.categoryComponent.getX() + b.categoryComponent.getWidth();
        this.y = b.categoryComponent.getY() + b.yPos;
        this.o = o;
    }

    @Override
    public void render() {
        FeralFontRenderer renderer = Gui.getClickGuiSettingFontRenderer();
        if (Dial.isLinked(this.mod, this.buttonSetting)) {
            ModuleComponent.drawDialMark(
                    this.moduleComponent.categoryComponent.getX() + 0.5F + this.xOffset / 2.0F,
                    this.moduleComponent.categoryComponent.getY() + this.o + 7.0F);
        }
        GL11.glPushMatrix();
        GL11.glScaled(0.5, 0.5, 0.5);
        renderer.drawString(
                renderer.fit(
                        (this.buttonSetting.isMethodButton
                                        ? "[=]  "
                                        : (this.buttonSetting.isToggled() ? "[+]  " : "[-]  "))
                                + this.buttonSetting.getName(),
                        (this.moduleComponent.categoryComponent.getWidth() - 8f) * 2f - this.xOffset),
                (this.moduleComponent.categoryComponent.getX() + 4.0F) * 2.0F + this.xOffset,
                (this.moduleComponent.categoryComponent.getY() + this.o + 4.0F) * 2.0F,
                this.buttonSetting.isToggled() ? ENABLED_COLOR : -1,
                false);
        GL11.glScaled(1.0, 1.0, 1.0);
        GL11.glPopMatrix();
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
        return this.buttonSetting.visible;
    }

    @Override
    public void drawScreen(int x, int y) {
        this.y = this.moduleComponent.categoryComponent.getModuleY() + this.o;
        this.x = this.moduleComponent.categoryComponent.getX();
    }

    @Override
    public boolean onClick(int x, int y, int b) {
        if (b == 1
                && !this.buttonSetting.isMethodButton
                && this.i(x, y)
                && this.moduleComponent.isOpened
                && this.moduleComponent.isVisible(this)) {
            Dial.toggleLink(this.mod, this.buttonSetting);
            return true;
        }

        if (this.i(x, y) && b == 0 && this.moduleComponent.isOpened && this.moduleComponent.isVisible(this)) {
            if (this.buttonSetting.isMethodButton) {
                this.buttonSetting.runMethod();
                return false;
            }

            this.buttonSetting.toggle();
            this.mod.guiButtonToggled(this.buttonSetting);
            if (Feral.currentProfile != null
                    && !this.mod.ignoreOnSave
                    && this.buttonSetting != Settings.keepUnsavedChanges) {
                Feral.currentProfile.getModule().saved = false;
            }
        }

        return false;
    }

    public boolean i(int x, int y) {
        return x > this.x
                && x < this.x + this.moduleComponent.categoryComponent.getWidth()
                && y > this.y
                && y < this.y + 11.0F;
    }
}
