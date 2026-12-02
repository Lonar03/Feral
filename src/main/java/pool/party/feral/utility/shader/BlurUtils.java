package pool.party.feral.utility.shader;

import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.shader.effects.Blur;

public class BlurUtils {
    public static void prepareBlur() {
        RenderUtils.updateResolution();
        Blur.get().startStencil();
    }

    public static void prepareBloom() {
        RenderUtils.updateResolution();
        pool.party.feral.utility.shader.effects.GlowShader.get().startCapture();
    }

    public static void blurEnd(int passes, float radius) {
        Blur.get().render(passes, radius);
    }

    public static void bloomEnd(int passes, float radius) {
        pool.party.feral.utility.shader.effects.GlowShader.get().render(passes, radius);
    }
}
