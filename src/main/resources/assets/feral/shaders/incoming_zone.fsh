#version 120

uniform vec2 dots[3], viewport; // Viewport: GUI scale, framebuffer height
uniform vec4 wave; // Center, radius, strength

float fade(float distance) {
    float t = clamp(distance, 0.0, 1.0);
    float alpha = 1.0 - t * t;
    return alpha * alpha;
}

vec4 over(vec4 dst, vec3 color, float alpha) {
    return vec4(color, 1.0) * alpha + dst * (1.0 - alpha);
}

void main() {
    // The box face clips these effects and provides the depth used for world occlusion.
    vec2 uv = gl_TexCoord[0].st;
    vec2 dx = dFdx(uv), dy = dFdy(uv);
    vec2 sides = min(uv, 1.0 - uv) / max(sqrt(dx * dx + dy * dy), vec2(0.00001));
    vec2 pixel = vec2(gl_FragCoord.x, viewport.y - gl_FragCoord.y) / viewport.x;
    vec4 result = over(vec4(0.0), vec3(1.0, 184.0 / 255.0, 176.0 / 255.0),
                      0.30 * fade(min(sides.x, sides.y) / (4.0 * viewport.x)));
    for (int i = 0; i < 3; i++) {
        result = over(result, vec3(239.0, 83.0, 80.0) / 255.0,
                      (104.0 / 255.0) * fade(distance(pixel, dots[i]) / 28.0));
    }
    result = over(result, vec3(88.0, 20.0, 32.0) / 255.0,
                  (100.0 / 255.0) * wave.w * fade(distance(pixel, wave.xy) / wave.z));
    gl_FragColor = vec4(result.rgb / max(result.a, 0.00001), result.a);
}
