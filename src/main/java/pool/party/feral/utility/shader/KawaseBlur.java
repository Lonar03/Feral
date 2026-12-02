package pool.party.feral.utility.shader;

import pool.party.feral.utility.RenderUtils;
import pool.party.feral.utility.shader.effects.Blur;

public final class KawaseBlur {
    private KawaseBlur() {}

    public static void renderBlur(int texture, int iterations, float offset) {
        RenderUtils.updateResolution();
        Blur blur = Blur.get();
        int saved = blur.stencil.colorTextureId;
        blur.stencil.colorTextureId = texture;

        try {
            blur.render(iterations, offset);
        } finally {
            blur.stencil.colorTextureId = saved;
        }
    }
}
