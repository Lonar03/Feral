package pool.party.feral.utility.shader;

import net.minecraft.client.Minecraft;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import pool.party.feral.utility.RenderUtils;

/** A conservative empty-space test for the two-pixel player outlines. */
public final class OutlineCoverage extends OutlineESPShader {
    private static final int TILE = 6;
    private static final int UNIT = 3;
    private static final String FRAGMENT = "#version 120\n"
            + "uniform sampler2D tex;\n"
            + "uniform vec2 texelSize;\n"
            + "const int tile = " + TILE + ";\n"
            + "void main() {\n"
            + "  vec2 origin = floor(gl_FragCoord.xy) * float(tile) + 0.5;\n"
            + "  float a = 0.0;\n"
            + "  for (int y = 0; y < tile; ++y)\n"
            + "    for (int x = 0; x < tile; ++x)\n"
            + "      a = max(a, texture2D(tex, (origin + vec2(x, y)) * texelSize).a);\n"
            + "  gl_FragColor = vec4(vec3(a > 0.0 ? 1.0 : 0.0), 1.0);\n"
            + "}\n";

    // At any UV, linear filtering includes every tile within half a tile (3 pixels)
    // on either axis. Thus even a single covered texel at a corner survives the test.
    static final String TEST = "uniform sampler2D coverage;\n"
            + "uniform vec2 coverageScale;\n"
            + "bool emptyTile(vec2 uv) {\n"
            + "  if (coverageScale.x == 0.0) return false;\n"
            + "  vec3 covered = texture2D(coverage, uv * coverageScale).rgb;\n"
            + "  return !any(greaterThan(covered, vec3(0.0)));\n"
            + "}\n";

    private RenderTarget tiles;

    public OutlineCoverage() {
        super(FRAGMENT);
    }

    public void release() {
        if (this.tiles != null) {
            this.tiles.destroyBuffers();
            this.tiles = null;
        }
    }

    @Override
    public void onLink() {
        this.cacheUniform("texelSize");
    }

    @Override
    public void onUse() {
        GL20.glUseProgram(this.programId);
    }

    public void draw(RenderTarget mask, OutlineESPShader outline) {
        RenderUtils.updateResolution();
        this.drawPrepared(mask, outline);
    }

    void drawPrepared(RenderTarget mask, OutlineESPShader outline) {
        if (this.isValid()) {
            this.build(mask);
        }
        outline.use();
        try {
            if (this.isValid()) {
                GlStateManager.activeTexture(GLX.GL_TEXTURE0 + UNIT);
                GlStateManager.bindTexture(this.tiles.colorTextureId);
                GlStateManager.activeTexture(GLX.GL_TEXTURE0);
                GL20.glUniform1i(outline.uniform("coverage"), UNIT);
                GL20.glUniform2f(
                        outline.uniform("coverageScale"),
                        (float) mask.viewWidth / (this.tiles.viewWidth * TILE),
                        (float) mask.viewHeight / (this.tiles.viewHeight * TILE));
            }
            GlStateManager.bindTexture(mask.colorTextureId);
            RenderUtils.screenQuad();
        } finally {
            outline.stop();
            if (this.isValid()) {
                GlStateManager.activeTexture(GLX.GL_TEXTURE0 + UNIT);
                GlStateManager.bindTexture(0);
                GlStateManager.activeTexture(GLX.GL_TEXTURE0);
            }
        }
    }

    private void build(RenderTarget mask) {
        int width = (mask.viewWidth + TILE - 1) / TILE;
        int height = (mask.viewHeight + TILE - 1) / TILE;
        if (this.tiles == null || this.tiles.viewWidth != width || this.tiles.viewHeight != height) {
            boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
            this.release();
            this.tiles = new RenderTarget(width, height, false);
            this.tiles.setFilterMode(GL11.GL_LINEAR);
            if (!depth) {
                GlStateManager.disableDepthTest();
            }
        }

        this.tiles.bindWrite(true);
        this.use();
        try {
            GL20.glUniform2f(this.uniform("texelSize"), 1.0F / mask.viewWidth, 1.0F / mask.viewHeight);
            GlStateManager.bindTexture(mask.colorTextureId);
            RenderUtils.screenQuad();
        } finally {
            this.stop();
            Minecraft.getInstance().getRenderTarget().bindWrite(true);
        }
    }
}
