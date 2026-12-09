// mode7-drive v6: magenta sky, blue city horizon and a dark circuit-board ground.
// Procedural cells and broad grey cross-tracks; one noise read, no external atlas.
// Whole-cycle drift and steering, bounded perspective, native SNES pixel grid.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(p * (180.0 / iResolution.y));
    vec2 uv = (s + 0.5 - vec2(0.5 * iResolution.x * (180.0 / iResolution.y), 90.0)) / 180.0;
    float ph = fract(iPhase);
    if (1.0 - ph < 0.0001) ph = 0.0;
    float sway = ps(ph);
    vec3 col = mix(vec3(1.0, 0.38, 0.69), vec3(0.72, 0.015, 0.65), clamp((uv.y - 0.08) * 2.4, 0.0, 1.0));
    // A narrow, luminous blue strip separates the skyline from the ground.
    if (uv.y < 0.12) col = vec3(0.10, 0.19, 0.57);
    float cityX = uv.x * 32.0 + 0.25 * sway;
    float ridge = 0.075 + 0.012 * ps(uv.x * 3.0 + 0.05 * sway);
    float roof = ridge + 0.020 * fract(floor(cityX) * 0.375);
    if (uv.y < roof) col = vec3(0.025, 0.035, 0.11);
    float lights = step(0.65, fract(cityX * 2.0)) * step(0.062, uv.y) * step(uv.y, 0.073);
    col = mix(col, vec3(0.20, 0.95, 1.0), lights);
    if (uv.y < 0.045){
        // Depth <= 16; cell and noise coordinates stay small in mediump.
        float depth = 0.5 / max(0.045 - uv.y, 0.03125);
        vec2 g = vec2(uv.x * depth + 0.35 * sway, depth + 8.0 * ph);
        vec2 tile = fract(g * 0.25) * 4.0;
        vec2 f = fract(tile * 4.0);
        vec2 cell = floor(tile * 4.0);
        vec3 n = texture2D(iNoise, (cell - 7.5) / 64.0).rgb;
        vec3 ink = mix(vec3(0.15, 0.90, 0.32), vec3(1.0, 0.25, 0.69), step(0.5, n.r));
        ink = mix(ink, vec3(0.20, 0.90, 1.0), step(0.64, n.g));
        ink = mix(ink, vec3(0.94, 0.94, 0.97), step(0.80, n.b));
        float trace = step(0.83, max(f.x, f.y));
        float pad = step(0.25, f.x) * step(f.x, 0.62) * step(0.25, f.y) * step(f.y, 0.62);
        col = mix(vec3(0.015, 0.018, 0.035), ink, max(0.40 * trace, pad));
        // Cross-tracks cut across the board; no central road or striped verges.
        float track = max(step(0.84, fract(g.x * 0.125 + 0.31)), step(0.82, fract(g.y * 0.125 + 0.65)));
        col = mix(col, vec3(0.39, 0.42, 0.49), track);
        float platform = step(abs(uv.x + 0.12), 0.22) * step(0.008, uv.y);
        col = mix(col, vec3(0.78, 0.83, 0.88), platform);
        col = mix(col, vec3(0.09, 0.13, 0.30), smoothstep(0.010, 0.045, uv.y) * (1.0 - platform));
    }
    o = vec4(col, 1.0);
}
