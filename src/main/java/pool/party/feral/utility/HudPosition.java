package pool.party.feral.utility;

import net.minecraft.client.render.Window;

/**
 * Where a draggable HUD element sits. Stored relative to the screen size (0-1) so it stays in the same spot when the
 * window is resized; {@link #getX()}/{@link #getY()} give the position in scaled GUI pixels.
 */
public final class HudPosition implements IMinecraftInstance {
    /** Absolute default position for a given scaled screen size. */
    public interface Default {
        float[] at(int width, int height);
    }

    /** Size of the element, to keep it fully on screen. */
    public interface Size {
        float width();

        float height();
    }

    private final Default defaultPosition;
    private final Size clampSize;
    private float posX = Float.NaN;
    private float posY = Float.NaN;
    private float relativeX = Float.NaN;
    private float relativeY = Float.NaN;

    public HudPosition(Default defaultPosition) {
        this(defaultPosition, null);
    }

    /** @param clampSize when set, the element is kept inside the screen */
    public HudPosition(Default defaultPosition, Size clampSize) {
        this.defaultPosition = defaultPosition;
        this.clampSize = clampSize;
    }

    /** Defaults to a fraction of the screen size, e.g. (0.5, 0.5) for the center. */
    public static HudPosition relative(float x, float y) {
        return new HudPosition((width, height) -> new float[] {width * x, height * y});
    }

    public float getX() {
        this.sync();
        return this.posX;
    }

    public float getY() {
        this.sync();
        return this.posY;
    }

    public float getRelativeX() {
        this.sync();
        return this.relativeX;
    }

    public float getRelativeY() {
        this.sync();
        return this.relativeY;
    }

    public void setRelative(float x, float y) {
        this.relativeX = x;
        this.relativeY = y;
        this.sync();
    }

    public void setAbsolute(float x, float y) {
        this.setAbsolute(x, y, new Window(mc));
    }

    public void setAbsolute(float x, float y, Window resolution) {
        this.posX = x;
        this.posY = y;
        this.clamp(resolution);
        this.relativeX = this.posX / Math.max(1, resolution.getWidth());
        this.relativeY = this.posY / Math.max(1, resolution.getHeight());
    }

    /** Back to the default position. */
    public void reset() {
        this.posX = Float.NaN;
        this.posY = Float.NaN;
        this.relativeX = Float.NaN;
        this.relativeY = Float.NaN;
        this.sync();
    }

    public void sync() {
        this.sync(new Window(mc));
    }

    /** Recomputes the absolute position for the current screen size. */
    public void sync(Window resolution) {
        int width = Math.max(1, resolution.getWidth());
        int height = Math.max(1, resolution.getHeight());
        if (Float.isNaN(this.relativeX) || Float.isNaN(this.relativeY)) {
            if (Float.isNaN(this.posX) || Float.isNaN(this.posY)) {
                float[] position = this.defaultPosition.at(width, height);
                this.posX = position[0];
                this.posY = position[1];
            }

            this.relativeX = this.posX / width;
            this.relativeY = this.posY / height;
        }

        this.posX = this.relativeX * width;
        this.posY = this.relativeY * height;
        this.clamp(resolution);
    }

    private void clamp(Window resolution) {
        if (this.clampSize != null) {
            float maxX = Math.max(0.0F, resolution.getWidth() - this.clampSize.width());
            float maxY = Math.max(0.0F, resolution.getHeight() - this.clampSize.height());
            this.posX = Math.max(0.0F, Math.min(maxX, this.posX));
            this.posY = Math.max(0.0F, Math.min(maxY, this.posY));
        }
    }
}
