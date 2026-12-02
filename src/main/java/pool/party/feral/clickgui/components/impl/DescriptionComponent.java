package pool.party.feral.clickgui.components.impl;

import org.lwjgl.opengl.GL11;
import pool.party.feral.clickgui.components.Component;
import pool.party.feral.module.impl.client.Gui;
import pool.party.feral.module.setting.impl.DescriptionSetting;
import pool.party.feral.utility.Theme;
import pool.party.feral.utility.font.FeralFontRenderer;

public class DescriptionComponent extends Component {
    public DescriptionSetting desc;
    private ModuleComponent p;
    public float o;
    public float x;
    public float y;

    public DescriptionComponent(DescriptionSetting desc, ModuleComponent b, float o) {
        this.desc = desc;
        this.p = b;
        this.x = b.categoryComponent.getX() + b.categoryComponent.getWidth();
        this.y = b.categoryComponent.getY() + b.yPos;
        this.o = o;
    }

    @Override
    public void render() {
        FeralFontRenderer renderer = Gui.getClickGuiSettingFontRenderer();
        GL11.glPushMatrix();
        GL11.glScaled(0.5, 0.5, 0.5);
        renderer.drawString(
                renderer.fit(this.desc.getDesc(), (this.p.categoryComponent.getWidth() - 8f) * 2f),
                (this.p.categoryComponent.getX() + 4.0F) * 2.0F,
                (this.p.categoryComponent.getY() + this.o + 4.0F) * 2.0F,
                Theme.getGradient(Theme.DESCRIPTOR[0], Theme.DESCRIPTOR[1], 0.0),
                true);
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
        return this.desc.visible;
    }
}
