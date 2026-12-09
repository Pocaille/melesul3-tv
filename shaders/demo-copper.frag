// rp-demo copper: eight horizontal metallic raster bars, five shade bands per side.
// Analytic stack instead of a per-bar loop: two parabolic sines, no textures/trig.
// 16 s loop: sway 3 turns, spacing 1 turn, palette 2 turns. 960x540 is a box bench target.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
vec3 pal(float u){
    float t = 4.0 * fract(u);
    vec3 a = vec3(1.0, 0.2, 0.6), b = vec3(0.2, 0.9, 1.0);
    vec3 c = vec3(1.0, 0.85, 0.2), d = vec3(0.45, 0.3, 1.0);
    if (t < 1.0) return mix(a, b, t);
    if (t < 2.0) return mix(b, c, t - 1.0);
    if (t < 3.0) return mix(c, d, t - 2.0);
    return mix(d, a, t - 3.0);
}
void mainImage(out vec4 o, in vec2 p){
    float ph = fract(iPhase);
    float y = p.y / iResolution.y - 0.5;
    float stack = (y - 0.08 * ps(3.0 * ph)) / (0.80 + 0.12 * ps(ph + 0.25)) + 0.5;
    float row = floor(stack * 8.0);
    float d = abs(fract(stack * 8.0) - 0.5) * 2.0;
    float band = min(floor(clamp(1.0 - d / 0.72, 0.0, 1.0) * 5.0) + 1.0, 5.0) / 5.0;
    vec3 col = pal(row * 0.25 + fract(2.0 * ph)) * band * (0.6 + 0.8 * band);
    col = mix(col, vec3(1.0), 0.5 * step(0.9, band));
    float mask = step(0.0, stack) * (1.0 - step(1.0, stack)) * (1.0 - step(0.72, d));
    vec3 bg = vec3(0.025, 0.015, 0.05) * (1.0 - abs(y));
    o = vec4(mix(bg, clamp(col, 0.0, 1.0), mask), 1.0);
}
