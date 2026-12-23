package pool.party.feral.utility.shader;

import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.shader.effects.GlowShader;

public final class KawaseBloom {
    private KawaseBloom() {}

    public static void renderBlur(int texture, int iterations, float offset) {
        RenderUtils.updateResolution();
        GlowShader.get().renderTexture(texture, iterations, offset, null);
    }

    static int prepareBlur(int texture, int iterations, float offset) {
        RenderUtils.updateResolution();
        return GlowShader.get().blurTexture(texture, iterations, offset, null);
    }
}
