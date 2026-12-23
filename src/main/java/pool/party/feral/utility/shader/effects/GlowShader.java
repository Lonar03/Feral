package pool.party.feral.utility.shader.effects;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.render.pipeline.RenderTarget;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.platform.GlStateManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import pool.party.feral.utility.RenderUtils;

public class GlowShader {
    private static final Minecraft mc = Minecraft.getInstance();
    private static GlowShader instance;
    // The original pass sampled unit 16. Drivers with only 16 units rejected the
    // draw, leaving only the edge. Preserve that appearance without the failed passes.
    private final boolean bloomSupported = GL11.glGetInteger(GL20.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS) > 16;
    private int iterations;
    private final Shader down;
    private final Shader up;
    private RenderTarget capture;
    private final List<RenderTarget> buffers = new ArrayList<>();

    public static GlowShader get() {
        if (instance == null) {
            instance = new GlowShader();
        }

        return instance;
    }

    public GlowShader() {
        this.up = new Shader(
                "#version 120\n\nuniform sampler2D inTexture, textureToCheck;\nuniform vec2 halfpixel, offset, iResolution;\nuniform int check;\n\nvoid main() {\n    vec2 uv = gl_FragCoord.xy / iResolution;\n\n    vec2 offset1 = vec2(-halfpixel.x, 0.0) * offset;\n    vec2 offset2 = vec2(-halfpixel.x, halfpixel.y) * offset;\n    vec2 offset3 = vec2(0.0, halfpixel.y * 2.0) * offset;\n    vec2 offset4 = vec2(halfpixel.x, halfpixel.y) * offset;\n    vec2 offset5 = vec2(halfpixel.x * 2.0, 0.0) * offset;\n    vec2 offset6 = vec2(halfpixel.x, -halfpixel.y) * offset;\n    vec2 offset7 = vec2(0.0, -halfpixel.y * 2.0) * offset;\n    vec2 offset8 = vec2(-halfpixel.x, -halfpixel.y) * offset;\n\n    vec4 sum = texture2D(inTexture, uv + offset1);\n    sum.rgb *= sum.a;\n    vec4 smpl1 = texture2D(inTexture, uv + offset2);\n    smpl1.rgb *= smpl1.a;\n    sum += smpl1 * 2.0;\n    vec4 smp2 = texture2D(inTexture, uv + offset3);\n    smp2.rgb *= smp2.a;\n    sum += smp2;\n    vec4 smp3 = texture2D(inTexture, uv + offset4);\n    smp3.rgb *= smp3.a;\n    sum += smp3 * 2.0;\n    vec4 smp4 = texture2D(inTexture, uv + offset5);\n    smp4.rgb *= smp4.a;\n    sum += smp4;\n    vec4 smp5 = texture2D(inTexture, uv + offset6);\n    smp5.rgb *= smp5.a;\n    sum += smp5 * 2.0;\n    vec4 smp6 = texture2D(inTexture, uv + offset7);\n    smp6.rgb *= smp6.a;\n    sum += smp6;\n    vec4 smp7 = texture2D(inTexture, uv + offset8);\n    smp7.rgb *= smp7.a;\n    sum += smp7 * 2.0;\n\n    vec4 result = sum / 12.0;\n    float checkAlpha = texture2D(textureToCheck, gl_TexCoord[0].st).a;\n    gl_FragColor = vec4(result.rgb / result.a, mix(result.a, result.a * (1.0 - checkAlpha), float(check)));\n}\n");
        this.down = new Shader(
                "#version 120\n\nuniform sampler2D inTexture;\nuniform vec2 offset, halfpixel, iResolution;\n\nvoid main() {\n    vec2 uv = gl_FragCoord.xy / iResolution;\n\n    vec4 sum = texture2D(inTexture, uv);\n    sum.rgb *= sum.a;\n    sum *= 4.0;\n    \n    vec4 smp1 = texture2D(inTexture, uv - halfpixel.xy * offset);\n    smp1.rgb *= smp1.a;\n    sum += smp1;\n    \n    vec4 smp2 = texture2D(inTexture, uv + halfpixel.xy * offset);\n    smp2.rgb *= smp2.a;\n    sum += smp2;\n    \n    vec4 smp3 = texture2D(inTexture, uv + vec2(halfpixel.x, -halfpixel.y) * offset);\n    smp3.rgb *= smp3.a;\n    sum += smp3;\n    \n    vec4 smp4 = texture2D(inTexture, uv - vec2(halfpixel.x, -halfpixel.y) * offset);\n    smp4.rgb *= smp4.a;\n    sum += smp4;\n    \n    vec4 result = sum / 8.0;\n    gl_FragColor = vec4(result.rgb / result.a, result.a);\n}\n");
    }

    public void render(int n, float f) {
        this.render(n, f, null);
    }

    void render(int n, float f, Integer framebuffer) {
        if (this.capture != null) {
            this.renderTexture(this.capture.colorTextureId, n, f, framebuffer);
        }
    }

    public void renderTexture(int texture, int n, float f, Integer framebuffer) {
        int bloom = this.blurTexture(texture, n, f, framebuffer);
        if (bloom != 0) {
            GlStateManager.bindTexture(bloom);
            RenderUtils.screenQuad();
            GlStateManager.bindTexture(0);
        }
    }

    /** Returns the final RGBA8 bloom texture for callers that composite it in their own shader. */
    public int blurTexture(int texture, int n, float f, Integer framebuffer) {
        RenderTarget main = mc.getRenderTarget();
        if (n > 0 && !(f <= 0.0F)) {
            if (!this.bloomSupported) {
                this.bindDestination(main, framebuffer, true);
                GlStateManager.enableAlphaTest();
                GlStateManager.alphaFunc(516, 0.0F);
                GlStateManager.enableBlend();
                GlStateManager.blendFunc(770, 771);
                return 0;
            }
            if (this.iterations != n || RenderUtils.needsNewFramebuffer(this.buffers.get(0))) {
                this.setup(n);
                this.iterations = n;
            }

            GlStateManager.enableAlphaTest();
            GlStateManager.alphaFunc(516, 0.0F);
            GlStateManager.enableBlend();
            GlStateManager.blendFunc(1, 1);
            GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            this.pass(this.buffers.get(1), texture, this.down, f);

            for (int i = 1; i < n; i++) {
                this.pass(this.buffers.get(i + 1), this.buffers.get(i).colorTextureId, this.down, f);
            }

            for (int level = n; level > 1; level--) {
                this.pass(this.buffers.get(level - 1), this.buffers.get(level).colorTextureId, this.up, f);
            }

            RenderTarget fb = this.buffers.get(0);
            this.beginPass(fb);
            this.up.use();
            this.up.uniformf("offset", f, f);
            this.up.uniformi("inTexture", 0);
            this.up.uniformi("check", 1);
            // Use a spare unit tracked by GlStateManager so that its binding cache stays valid.
            this.up.uniformi("textureToCheck", 3);
            this.up.uniformf("halfpixel", 1.0F / fb.viewWidth, 1.0F / fb.viewHeight);
            this.up.uniformf("iResolution", fb.viewWidth, fb.viewHeight);
            GlStateManager.activeTexture(GLX.GL_TEXTURE0 + 3);
            GlStateManager.bindTexture(texture);
            GlStateManager.activeTexture(GLX.GL_TEXTURE0);
            GlStateManager.bindTexture(this.buffers.get(1).colorTextureId);
            RenderUtils.screenQuad();
            this.up.stop();
            GlStateManager.activeTexture(GLX.GL_TEXTURE0 + 3);
            GlStateManager.bindTexture(0);
            GlStateManager.activeTexture(GLX.GL_TEXTURE0);
            GlStateManager.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
            this.bindDestination(main, framebuffer, false);
            GlStateManager.blendFunc(770, 771);
            return fb.colorTextureId;
        } else {
            this.bindDestination(main, framebuffer, true);
            return 0;
        }
    }

    private void setup(int levels) {
        for (RenderTarget fb : this.buffers) {
            fb.destroyBuffers();
        }

        this.buffers.clear();
        // Every level receives a single screen quad. No geometry needs a depth attachment.
        this.buffers.add(new RenderTarget(mc.width, mc.height, false));

        for (int n = 1; n <= levels; n++) {
            RenderTarget previous = this.buffers.get(n - 1);
            RenderTarget fb =
                    new RenderTarget(Math.max(1, previous.viewWidth / 2), Math.max(1, previous.viewHeight / 2), false);
            fb.setFilterMode(9729);
            GlStateManager.bindTexture(fb.colorTextureId);
            GL11.glTexParameteri(3553, 10242, 33648);
            GL11.glTexParameteri(3553, 10243, 33648);
            GlStateManager.bindTexture(0);
            this.buffers.add(fb);
        }
    }

    private void beginPass(RenderTarget fb) {
        // RenderTarget.clear() binds, sets the viewport, then unbinds. Stay bound for the draw.
        fb.bindWrite(true);
        GlStateManager.clearColor(1.0F, 1.0F, 1.0F, 0.0F);
        GlStateManager.clear(GL11.GL_COLOR_BUFFER_BIT);
    }

    private void pass(RenderTarget fb, int texture, Shader shader, float f) {
        this.beginPass(fb);
        shader.use();
        GlStateManager.bindTexture(texture);
        shader.uniformf("offset", f, f);
        shader.uniformi("inTexture", 0);
        shader.uniformi("check", 0);
        if (shader == this.up) {
            // The intermediate upsample ignores the mask. Don't sample an unbound unit.
            shader.uniformi("textureToCheck", 0);
        }
        shader.uniformf("halfpixel", 1.0F / fb.viewWidth, 1.0F / fb.viewHeight);
        shader.uniformf("iResolution", fb.viewWidth, fb.viewHeight);
        RenderUtils.screenQuad();
        shader.stop();
    }

    public void startCapture() {
        this.capture = RenderUtils.createFrameBuffer(this.capture, false);
        this.capture.clear();
        this.capture.bindWrite(false);
    }

    public void render(RenderTarget fb, int n, float f) {
        this.renderTexture(fb.colorTextureId, n, f, null);
    }

    private void bindDestination(RenderTarget main, Integer framebuffer, boolean updateViewport) {
        if (framebuffer != null && framebuffer != main.frameBufferId) {
            GLX.bindFramebuffer(GLX.GL_FRAMEBUFFER, framebuffer);
        } else {
            main.bindWrite(updateViewport);
        }
    }
}
