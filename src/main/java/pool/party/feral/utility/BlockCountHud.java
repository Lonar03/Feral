package pool.party.feral.utility;

import java.util.function.IntSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.render.Window;
import net.minecraft.client.render.platform.GlStateManager;
import pool.party.feral.clickgui.HudPositionEditor;

/** The independently positioned block counter shared by the player modules. */
public final class BlockCountHud {
    private final Minecraft mc;
    private final IntSupplier count;
    private final HudPosition position;

    public BlockCountHud(Minecraft mc, IntSupplier count) {
        this.mc = mc;
        this.count = count;
        this.position = new HudPosition((width, height) ->
                new float[] {width / 2.0F + 9.0F, height / 2.0F - mc.textRenderer.fontHeight / 2.0F + 1.0F});
    }

    public float getPosX() {
        return position.getX();
    }

    public float getPosY() {
        return position.getY();
    }

    public float getRelativePosX() {
        return position.getRelativeX();
    }

    public float getRelativePosY() {
        return position.getRelativeY();
    }

    public void setRelativePosition(float normalizedX, float normalizedY) {
        position.setRelative(normalizedX, normalizedY);
    }

    public void setAbsolutePosition(float absoluteX, float absoluteY) {
        position.setAbsolute(absoluteX, absoluteY);
    }

    public void render(int alpha) {
        render(alpha, false);
    }

    private void render(int alpha, boolean editing) {
        int blocks = count.getAsInt();
        if (editing && blocks == 0) {
            blocks = 64;
        }
        String color = "§";
        if (blocks <= 5) {
            color = color + "c";
        } else if (blocks <= 15) {
            color = color + "6";
        } else if (blocks <= 25) {
            color = color + "e";
        } else {
            color = "";
        }
        int colorAlpha = Utils.mergeAlpha(-1, alpha);
        Window scaledResolution = new Window(mc);
        position.sync(scaledResolution);
        GlStateManager.pushMatrix();
        GlStateManager.enableBlend();
        GlStateManager.blendFunc(770, 771);
        mc.textRenderer.drawWithShadow(
                color + blocks + " §rblock" + (blocks == 1 ? "" : "s"), position.getX(), position.getY(), colorAlpha);
        GlStateManager.disableBlend();
        GlStateManager.popMatrix();
    }

    public Screen editScreen() {
        return new EditScreen();
    }

    private class EditScreen extends HudPositionEditor {
        private EditScreen() {
            super("Edit the position by dragging.", 20);
        }

        @Override
        protected void syncAnchor(Window window) {
            position.sync(window);
        }

        @Override
        protected float anchorX() {
            return position.getX();
        }

        @Override
        protected float anchorY() {
            return position.getY();
        }

        @Override
        protected void drawPreview(float x, float y, Window window) {
            position.setAbsolute(x, y, window);
            BlockCountHud.this.render(255, true);
        }

        @Override
        protected boolean hitsPreview(int mouseX, int mouseY) {
            int blocks = count.getAsInt();
            if (blocks == 0) {
                blocks = 64;
            }
            String text = blocks + " block" + (blocks == 1 ? "" : "s");
            int textWidth = this.textRenderer.getWidth(text);
            int textHeight = this.textRenderer.fontHeight;
            float minX = position.getX() - 2.0F;
            float minY = position.getY() - 2.0F;
            float maxX = position.getX() + textWidth + 2.0F;
            float maxY = position.getY() + textHeight + 2.0F;
            return mouseX >= minX && mouseX <= maxX && mouseY >= minY && mouseY <= maxY;
        }

        @Override
        protected void resetAnchor() {
            position.reset();
        }
    }
}
