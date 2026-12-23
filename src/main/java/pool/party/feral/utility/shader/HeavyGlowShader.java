package pool.party.feral.utility.shader;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import org.lwjgl.opengl.GL20;

public final class HeavyGlowShader {
    private final MaskShader mask = new MaskShader();
    private final EdgeShader edge = new EdgeShader();
    private int maskColor;
    private boolean maskActive;

    public boolean isValid() {
        return this.mask.isValid() && this.edge.isValid();
    }

    public void useMask(int color) {
        // Rebind after entity layers, but the uniform belongs to this program and persists.
        this.mask.use();
        if (!this.maskActive || this.maskColor != color) {
            GL20.glUniform3f(
                    this.mask.uniform("color"),
                    (color >> 16 & 0xFF) / 255.0F,
                    (color >> 8 & 0xFF) / 255.0F,
                    (color & 0xFF) / 255.0F);
            this.maskColor = color;
            this.maskActive = true;
        }
    }

    public void stopMask() {
        this.mask.stop();
        this.maskActive = false;
    }

    public void render(RenderTarget source, OutlineCoverage coverage) {
        this.edge.bloom = KawaseBloom.prepareBlur(source.colorTextureId, 2, 6.5F);
        try {
            coverage.drawPrepared(source, this.edge);
        } finally {
            if (this.edge.bloom != 0) {
                GlStateManager.activeTexture(GLX.GL_TEXTURE0 + 4);
                GlStateManager.bindTexture(0);
                GlStateManager.activeTexture(GLX.GL_TEXTURE0);
            }
        }
    }

    private static final class EdgeShader extends OutlineESPShader {
        private int bloom;
        private static final String FRAGMENT = "#version 120\n"
                + OutlineCoverage.TEST
                + "uniform sampler2D tex;\n"
                + "uniform sampler2D bloom;\n"
                + "uniform bool hasBloom;\n"
                + "uniform vec2 texelSize;\n"
                + "vec4 pick(vec2 uv, vec2 p) {\n"
                + "  vec4 c;\n"
                + "  c = texture2D(tex, uv + vec2(p.x, 0.0)); if (c.a > 0.1) return c;\n"
                + "  c = texture2D(tex, uv + vec2(-p.x, 0.0)); if (c.a > 0.1) return c;\n"
                + "  c = texture2D(tex, uv + vec2(0.0, p.y)); if (c.a > 0.1) return c;\n"
                + "  c = texture2D(tex, uv + vec2(0.0, -p.y)); if (c.a > 0.1) return c;\n"
                + "  c = texture2D(tex, uv + vec2(p.x, p.y)); if (c.a > 0.1) return c;\n"
                + "  c = texture2D(tex, uv + vec2(-p.x, p.y)); if (c.a > 0.1) return c;\n"
                + "  c = texture2D(tex, uv + vec2(p.x, -p.y)); if (c.a > 0.1) return c;\n"
                + "  c = texture2D(tex, uv + vec2(-p.x, -p.y)); if (c.a > 0.1) return c;\n"
                + "  return vec4(0.0);\n"
                + "}\n"
                + "void main() {\n"
                + "  vec2 uv = gl_TexCoord[0].st;\n"
                // Edges are opaque, so they replace the bloom in the original two draws.
                + "  gl_FragColor = hasBloom ? texture2D(bloom, uv) : vec4(0.0);\n"
                + "  if (emptyTile(uv)) return;\n"
                + "  if (texture2D(tex, uv).a > 0.1) return;\n"
                + "  vec4 c = pick(uv, texelSize);\n"
                + "  if (c.a <= 0.1) c = pick(uv, texelSize * 2.0);\n"
                + "  if (c.a <= 0.1) return;\n"
                + "  gl_FragColor = vec4(c.rgb, 1.0);\n"
                + "}";

        private EdgeShader() {
            super(FRAGMENT);
        }

        @Override
        public void onLink() {
            this.cacheUniform("texelSize");
            this.cacheUniform("coverage");
            this.cacheUniform("coverageScale");
            this.cacheUniform("bloom");
            this.cacheUniform("hasBloom");
        }

        @Override
        public void onUse() {
            GL20.glUseProgram(this.programId);
            Minecraft mc = Minecraft.getInstance();
            GL20.glUniform2f(this.uniform("texelSize"), 1.0F / mc.width, 1.0F / mc.height);
            GL20.glUniform1i(this.uniform("hasBloom"), this.bloom != 0 ? 1 : 0);
            if (this.bloom != 0) {
                GlStateManager.activeTexture(GLX.GL_TEXTURE0 + 4);
                GlStateManager.bindTexture(this.bloom);
                GlStateManager.activeTexture(GLX.GL_TEXTURE0);
                GL20.glUniform1i(this.uniform("bloom"), 4);
            }
        }
    }

    private static final class MaskShader extends OutlineESPShader {
        private static final String VERTEX =
                "#version 120\nvarying float glint;\nvoid main() {\n  mat4 m = gl_TextureMatrix[0];\n  float delta = abs(m[0][0] - 1.0) + abs(m[0][1]) + abs(m[1][0]) + abs(m[1][1] - 1.0) + abs(m[3][0]) + abs(m[3][1]);\n  glint = step(0.001, delta);\n  gl_TexCoord[0] = gl_MultiTexCoord0;\n  gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;\n}";
        private static final String FRAGMENT =
                "#version 120\nuniform sampler2D tex;\nuniform vec3 color;\nvarying float glint;\nvoid main() {\n  if (glint > 0.5 || texture2D(tex, gl_TexCoord[0].st).a <= 0.001) discard;\n  gl_FragColor = vec4(color, 1.0);\n}";

        private MaskShader() {
            super(FRAGMENT, VERTEX);
        }

        @Override
        public void onLink() {
            this.cacheUniform("color");
        }

        @Override
        public void onUse() {
            GL20.glUseProgram(this.programId);
        }
    }
}
