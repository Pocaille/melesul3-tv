// gng-lava-cavern v1, reimagined for Mali-450: molten river, hanging rocks, rising embers.
// Native 320x180 pixels, four colours, computed 4x4 Bayer dither. No private assets.
// All motion repeats over the 20 s loop. Noise coordinates stay within 0.16 of zero.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
float b2(vec2 p){
    vec2 b = mod(p, 2.0);
    return 2.0 * b.x + 3.0 * b.y - 4.0 * b.x * b.y;
}
float dither(vec2 p){ return (4.0 * b2(p) + b2(floor(p * 0.5)) + 0.5) / 16.0; }
vec3 palette(float v, vec2 s){
    float k = floor(clamp(v, 0.0, 1.0) * 3.0 + dither(s));
    return mix(mix(vec3(0.025, 0.008, 0.02), vec3(0.29, 0.035, 0.025), step(0.5, k)),
               mix(vec3(0.98, 0.30, 0.025), vec3(1.0, 0.94, 0.40), step(2.5, k)), step(1.5, k));
}
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(p * (180.0 / iResolution.y));
    vec2 uv = (s + 0.5 - vec2(0.5 * iResolution.x * (180.0 / iResolution.y), 90.0)) / 180.0;
    float ph = fract(iPhase);
    // Stabilize the last 0.002 s too, when the host reports 0.999999 instead of 1.
    if (1.0 - ph < 0.0001) ph = 0.0;
    float flow = fract(ph * 4.0);
    float shimmer = ps(uv.y * 4.0 + fract(ph * 3.0));
    uv.x += 0.008 * shimmer;
    // Two repeating triangular rock layers; tips are lit by the river below.
    float back = fract(uv.x * 0.5 + 0.015 * ps(ph));
    float front = fract(uv.x * 0.5 + 0.01 * ps(fract(ph * 2.0)));
    float bh = 0.13 + 0.20 * fract(floor(back * 12.0) * 0.37);
    float fh = 0.26 + 0.25 * fract(floor(front * 8.0) * 0.43 + 0.2);
    float ceiling = 0.44 + 0.025 * ps(front * 3.0);
    float shade = 0.09 + 0.23 / (1.0 + 5.0 * max(uv.y + 0.08, 0.0));
    if (uv.y > 0.45 - bh * (1.0 - abs(2.0 * fract(back * 12.0) - 1.0))) shade = 0.42;
    if (uv.y > ceiling - fh * (1.0 - abs(2.0 * fract(front * 8.0) - 1.0)))
        shade = 0.30 + 0.22 * (0.5 - uv.y) + 0.035 * ps(front * 16.0);
    if (uv.y < -0.06){
        float depth = -0.06 - uv.y;
        float center = 0.08 * ps(depth * 0.7 + ph);
        float width = 0.04 + 1.38 * sqrt(depth);
        float bank = abs(uv.x - center) - width;
        vec2 c = vec2(uv.x * 7.0, depth * 10.0) + vec2(0.0, 0.8 * ps(ph));
        float rock = texture2D(iNoise, c / 64.0).r;
        shade = 0.07 + 0.23 * (1.0 - smoothstep(0.0, 0.14, bank)) + 0.08 * rock;
        if (bank < 0.0){
            float ripple = ps(uv.x * 3.0 + 0.2 * ps(depth * 5.0 - flow));
            float crust = ps(depth * 8.0 - flow + 0.3 * ripple);
            float core = 1.0 - smoothstep(0.1, 0.95, abs(uv.x - center) / width);
            shade = 0.58 + 0.33 * core + 0.12 * crust * ripple + 0.06 * rock;
        }
    }
    // One ember per horizontal cell; it is invisible at the life-cycle wrap.
    float cell = floor((uv.x + 1.0) * 4.0);
    float life = fract(fract(ph * 3.0) + fract(cell * 0.37));
    vec2 ember = vec2(fract((uv.x + 1.0) * 4.0) - 0.5, uv.y + 0.08 - life * 0.47);
    float spark = (1.0 - step(0.025, abs(ember.x))) * (1.0 - step(0.006, abs(ember.y)));
    shade += 0.65 * spark * smoothstep(0.0, 0.15, life) * (1.0 - smoothstep(0.75, 1.0, life));
    o = vec4(palette(shade, s), 1.0);
}
