package pool.party.feral.utility;

import java.util.function.BooleanSupplier;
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
    private final BooleanSupplier syncEnabled;
    private final HudPosition position;
    private long revision = -1;
    private boolean synced;
    private int blocks;
    private int textCount = -1;
    private String text;

    public BlockCountHud(Minecraft mc, IntSupplier count) {
        this(mc, count, () -> false);
    }

    public BlockCountHud(Minecraft mc, IntSupplier count, BooleanSupplier syncEnabled) {
        this.mc = mc;
        this.count = count;
        this.syncEnabled = syncEnabled;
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

    private int displayedCount(boolean editing) {
        if (mc.player == null || mc.player.inventory == null) return editing ? 64 : 0;
        long current = RenderInventory.revision();
        // Changing Auto Swap or creative mode can switch the count source without changing slots.
        boolean sync = syncEnabled.getAsBoolean();
        if (revision != current || synced != sync) {
            blocks = count.getAsInt();
            revision = current;
            synced = sync;
        }
        return editing && blocks == 0 ? 64 : blocks;
    }

    private static String label(int blocks) {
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
        return color + blocks + " §rblock" + (blocks == 1 ? "" : "s");
    }

    private void render(int alpha, boolean editing) {
        int shown = displayedCount(editing);
        if (shown != textCount || text == null) {
            text = label(shown);
            textCount = shown;
        }
        int colorAlpha = Utils.mergeAlpha(-1, alpha);
        Window scaledResolution = new Window(mc);
        position.sync(scaledResolution);
        GlStateManager.pushMatrix();
        GlStateManager.enableBlend();
        GlStateManager.blendFunc(770, 771);
        mc.textRenderer.drawWithShadow(text, position.getX(), position.getY(), colorAlpha);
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
            int blocks = displayedCount(true);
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
