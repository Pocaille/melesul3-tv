// cv-castle-approach v1: violet sky, patterned moon, black castle at right and iron gate.
// Autonomous four-colour pixel art; computed 4x4 Bayer dither, no textures.
// A slow lateral sway keeps the castle visible; clouds and gate repeat in whole cycles (24 s).
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
float b2(vec2 p){ vec2 b = mod(p, 2.0); return 2.0 * b.x + 3.0 * b.y - 4.0 * b.x * b.y; }
float dither(vec2 p){ return (4.0 * b2(p) + b2(floor(p * 0.5)) + 0.5) / 16.0; }
float box(vec2 p, vec2 size){ return step(max(abs(p.x) - size.x, abs(p.y) - size.y), 0.0); }
float tower(vec2 p, float w, float h){
    float roof = h + max(0.0, 1.0 - abs(p.x) / w) * 0.12;
    return (1.0 - step(w, abs(p.x))) * step(-0.08, p.y) * step(p.y, roof);
}
float bat(vec2 p, float flap){
    float body = box(p, vec2(0.007, 0.012));
    float wing = box(vec2(p.x, p.y - abs(p.x) * flap), vec2(0.035, 0.005));
    return max(body, wing);
}
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(p * (180.0 / iResolution.y));
    vec2 uv = (s + 0.5 - vec2(0.5 * iResolution.x * (180.0 / iResolution.y), 90.0)) / 180.0;
    float ph = fract(iPhase);
    float sway = ps(ph);
    vec2 moon = uv - vec2(0.25 + 0.015 * sway, 0.22);
    float radius = length(moon);
    float shade = 0.24 + 0.13 * (uv.y + 0.5) + 0.28 * (1.0 - smoothstep(0.10, 0.56, radius));
    if (radius < 0.17) shade = 0.82 + 0.12 * ps(moon.x * 7.0 + 0.3 * ps(moon.y * 9.0));
    float cloud = ps(uv.x * 1.4 + ph + 0.14 * ps(uv.y * 2.0));
    shade -= 0.12 * smoothstep(0.3, 0.85, cloud) * smoothstep(0.02, 0.32, uv.y);
    float flap = 0.3 + 0.5 * ps(fract(ph * 12.0));
    vec2 b1 = uv - vec2(0.38 + 0.09 * sway, 0.34 + 0.035 * ps(fract(ph * 2.0)));
    vec2 b2p = uv - vec2(0.27 + 0.18 * ps(ph + 0.4), 0.15 + 0.06 * ps(fract(ph * 2.0) + 0.3));
    shade = mix(shade, 0.025, max(bat(b1, flap), bat(b2p, -flap)));
    float hill = -0.14 + 0.06 * ps(uv.x * 0.65 + ph);
    if (uv.y < hill) shade = 0.24;
    vec2 c = uv - vec2(0.22 + 0.06 * sway, -0.02);
    float castle = max(tower(c + vec2(0.16, 0.0), 0.08, 0.32), max(tower(c - vec2(0.03, 0.0), 0.077, 0.25),
                       tower(c - vec2(0.25, 0.0), 0.06, 0.13)));
    castle = max(castle, box(c - vec2(0.12, -0.015), vec2(0.39, 0.075)));
    if (castle > 0.5){
        shade = 0.0;
        float windows = max(box(c - vec2(-0.16, 0.23), vec2(0.009, 0.021)),
                            box(c - vec2(0.03, 0.17), vec2(0.008, 0.018)));
        shade += windows;
    }
    float ridge = -0.28 + 0.035 * ps(uv.x * 2.0 + fract(ph * 2.0));
    vec2 grave = vec2(fract(uv.x * 3.0 + fract(ph * 2.0)) - 0.5, uv.y - ridge);
    float cross = max(box(grave - vec2(0.0, 0.045), vec2(0.018, 0.06)),
                      box(grave - vec2(0.0, 0.075), vec2(0.065, 0.009)));
    if (uv.y < ridge || cross > 0.5) shade = 0.105;
    // Gate: four bars per repeating stone pillar; all scrolls close exactly.
    float gx = abs(fract(uv.x * 8.0 + fract(ph * 8.0)) - 0.5);
    float spearTop = -0.08 + 0.045 * max(0.0, 1.0 - gx * 6.0);
    float bars = (1.0 - step(0.045, gx)) * step(uv.y, -0.08);
    bars = max(bars, (1.0 - step(0.16, gx)) * step(uv.y, spearTop) * step(-0.08, uv.y));
    float pillar = abs(fract(uv.x * 2.0 + fract(ph * 2.0)) - 0.5);
    float gate = max(bars, (1.0 - step(0.065, pillar)) * step(uv.y, 0.10));
    gate = max(gate, (1.0 - step(0.09, pillar)) * box(vec2(0.0, uv.y - 0.10), vec2(1.0, 0.012)));
    gate = max(gate, max(1.0 - step(0.008, abs(uv.y + 0.17)), 1.0 - step(0.009, abs(uv.y + 0.39))));
    if (gate > 0.5 || uv.y < -0.45) shade = 0.025;
    float k = floor(clamp(shade, 0.0, 1.0) * 3.0 + dither(s));
    vec3 col = mix(mix(vec3(0.012, 0.004, 0.025), vec3(0.24, 0.055, 0.32), step(0.5, k)),
                   mix(vec3(0.43, 0.64, 0.69), vec3(0.78, 0.94, 0.88), step(2.5, k)), step(1.5, k));
    o = vec4(col, 1.0);
}
