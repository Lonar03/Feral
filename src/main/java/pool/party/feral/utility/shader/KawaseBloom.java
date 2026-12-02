package pool.party.feral.utility.shader;

import net.minecraft.client.render.pipeline.RenderTarget;
import pool.party.feral.utility.RenderUtils;

public final class KawaseBloom {
    private static RenderTarget source;

    private KawaseBloom() {}

    public static void renderBlur(int texture, int iterations, float offset) {
        RenderUtils.updateResolution();
        if (source == null) {
            source = new RenderTarget(1, 1, false);
        }

        int saved = source.colorTextureId;
        source.colorTextureId = texture;

        try {
            pool.party.feral.utility.shader.effects.GlowShader.get().render(source, iterations, offset);
        } finally {
            source.colorTextureId = saved;
        }
    }
}
