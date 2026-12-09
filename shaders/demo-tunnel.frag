// rp-demo: vivid checker tunnel, no letters. 16 s: 3 twists, 32 rows, 2 palette turns.
// Fixed 180-line pixel grid, including the 480x270 step; display with nearest.
// atan approximation in turns: max error about 0.0006 turns; no native trig.
float angleTurn(vec2 p){
    vec2 b = abs(p);
    float t = min(b.x, b.y) / max(max(b.x, b.y), 0.003);
    float a = t * (0.125 + 0.04345 * (1.0 - t));
    if (b.y > b.x) a = 0.25 - a;
    if (p.x < 0.0) a = 0.5 - a;
    if (p.y < 0.0) a = -a;
    return a;
}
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
    float k = 180.0 / iResolution.y;
    vec2 q = (floor(p * k) + 0.5 - 0.5 * iResolution.xy * k) / 180.0;
    float ph = fract(iPhase);
    float r = max(length(q), 0.04); // 1/r <= 25; the cap is hidden by black fog.
    float u = 12.0 * fract(angleTurn(q) + fract(3.0 * ph));
    float w = 0.48 / r + 2.0 * fract(16.0 * ph);
    float checker = step(0.25, fract(0.5 * (floor(u) + floor(w))));
    vec3 c = pal(floor(u) / 12.0 + fract(2.0 * ph));
    c *= mix(0.10, 1.0, checker) * smoothstep(0.04, 0.34, r);
    o = vec4(c, 1.0);
}
