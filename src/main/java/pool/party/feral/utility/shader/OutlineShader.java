package pool.party.feral.utility.shader;

import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL20;

public class OutlineShader extends OutlineESPShader {
    /** Outline width in pixels (MobESP's Outline thickness). */
    private float kernel = 2.0F;

    public void setKernel(float kernel) {
        this.kernel = Math.max(1.0F, kernel);
    }

    private static final String FRAG = "#version 120\n"
            + OutlineCoverage.TEST
            + "uniform sampler2D tex;\n"
            + "uniform vec2 texelSize;\n"
            + "uniform float kernel;\n"
            + "void main() {\n"
            + "  vec2 uv = gl_TexCoord[0].xy;\n"
            + "  gl_FragColor = vec4(0.0);\n"
            + "  if (emptyTile(uv)) return;\n"
            + "  if (texture2D(tex, uv).a > 0.0) return;\n"
            + "  for (float dx = -kernel; dx <= kernel; dx += 1.0)\n"
            + "    for (float dy = -kernel; dy <= kernel; dy += 1.0) {\n"
            + "      vec4 n = texture2D(tex, uv + vec2(dx, dy) * texelSize);\n"
            + "      if (n.a > 0.0) gl_FragColor = n;\n"
            + "    }\n"
            + "}";

    public OutlineShader() {
        super(FRAG);
    }

    @Override
    public void onLink() {
        this.cacheUniform("texelSize");
        this.cacheUniform("kernel");
        this.cacheUniform("coverage");
        this.cacheUniform("coverageScale");
    }

    @Override
    public void onUse() {
        GL20.glUseProgram(this.programId);
        Minecraft mc = Minecraft.getInstance();
        GL20.glUniform2f(this.uniform("texelSize"), 1.0F / mc.width, 1.0F / mc.height);
        GL20.glUniform1f(this.uniform("kernel"), this.kernel);
    }
}
