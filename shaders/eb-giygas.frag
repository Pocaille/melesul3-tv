// EarthBound "Giygas" boss background: light port of looks/earthbound-psi v2, preset giygas (values written in, no parameter).
// Idea: a blood-red boil of noise bent by a sine domain warp, cut into 4 flat colours (black, dark, mid, bright red) that crawl by
// palette cycling, a dim counter-swirl added on top, per-scanline waves (SNES HDMA) and a dark/bright strobe every second.
// Drawn on a grid of SNES pixels (2x2 screen pixels at 640x360, eb-giygas.json: nearest). One loop = 16 s: every motion is
// iPhase x a whole number of cycles (phase 0 = phase 1). fp16: no trig call (ps() is a parabolic sine), no float ==, and the
// texture coordinates stay within 20 texels of 0 (the boil never scrolls): a uv near 1 has only 1/32 texel of precision in fp16.

float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }   // ~ sin(2 pi u), period 1

// iNoise (64x64, repeat, linear) read with a smoothed texel position: no straight creases in the bands. c in texels, |c| < 20.
vec4 tex(vec2 c){
    vec2 x = c + 0.5;
    vec2 i = floor(x), f = x - i;
    return texture2D(iNoise, (i - 0.5) / 64.0 + f * f * (3.0 - 2.0 * f) / 64.0);
}

vec3 pal(float i, vec3 c0, vec3 c1, vec3 c2, vec3 c3){
    return mix(mix(c0, c1, step(0.5, i)), mix(c2, c3, step(2.5, i)), step(1.5, i));
}

void mainImage(out vec4 o, in vec2 p){
    float z = max(1.0, floor(iResolution.y / 180.0 + 0.25));         // screen pixels per SNES pixel
    float lines = floor(iResolution.y / z);
    vec2 s = floor(p / z);
    float ph = iPhase;
    // one value per frame: compression swing (3 cycles), wander of the layers (5, 9, 4, 13 cycles)
    float comp = 0.3 * ps(3.0 * ph);
    vec2 wander = 28.0 * vec2(ps(5.0 * ph) + 0.5 * ps(9.0 * ph + 0.3), ps(4.0 * ph + 0.85) + 0.6 * ps(13.0 * ph + 0.1));
    vec4 a = fract(ph * vec4(3.0, 4.0, 2.0, 5.0) + vec4(0.0, 0.25, 0.6, 0.1));
    // layer 1: scanlines squeezed around the centre + vertical sine (refraction); layer 2: horizontal sine per scanline
    float sy = (s.y - 0.5 * lines) * (1.0 + comp) + 0.5 * lines + 10.0 * ps(s.y / 200.0 + fract(8.0 * ph));
    vec2 m1 = floor(vec2(s.x, sy) + wander + 0.5);
    vec2 m2 = floor(vec2(s.x + 12.0 * ps(s.y / 120.0 + fract(12.0 * ph)), s.y) - 1.3 * wander + 0.5);
    // sine domain warp, its strength varies across the picture (calm folds here, torn knots there)
    vec2 P = m1 / 92.0;
    float w = 0.3 + 0.8 * smoothstep(0.05, 0.6, ps(0.11 * P.x + 0.07 * P.y + 0.2) * ps(0.09 * P.y - 0.05 * P.x + 0.6));
    vec2 d = w * vec2(ps(0.37 * P.y + 0.21 * P.x + a.x), ps(0.31 * P.x - 0.17 * P.y + a.y));
    vec2 q = P + d;
    q += 0.25 * vec2(ps(0.5 * q.y + a.y + 0.25), ps(0.43 * q.x + a.x + 0.5));
    // two texture reads, both from computed coordinates (none depends on the other): layer 1, layer 2 (finer, other drift)
    vec4 A = tex(1.1 * q + 0.3 * vec2(ps(a.z + 0.25), ps(a.w)));
    vec4 B = tex(mat2(1.6, 1.2, -1.2, 1.6) * (m2 / 60.0 + 0.8 * d) - vec2(0.0, 6.0));
    float f1 = 0.75 * A.r + 0.25 * B.g, f2 = 0.65 * B.b + 0.35 * A.a;
    // bands: 4 palette indices, cycled 64 steps per loop (layer 1) and 48 steps backwards (layer 2), shift kept below 1
    float i1 = floor(4.0 * fract(8.0 * f1 + fract(floor(ph * 64.0) * 0.25)));
    float i2 = floor(4.0 * fract(8.0 * f2 + fract(-floor(ph * 48.0) * 0.25)));
    float u = fract(8.0 * ph);
    float st = smoothstep(0.22, 0.28, u) - smoothstep(0.72, 0.78, u);  // strobe: 16 switches per loop, dark at the seam
    vec3 c1 = pal(i1, vec3(0.0), vec3(0.157, 0.0, 0.0), vec3(0.439, 0.031, 0.031), vec3(0.816, 0.125, 0.094));
    c1 = mix(c1, vec3(0.282, 0.0, 0.0) + 0.78 * c1 + vec3(0.0, 0.094, 0.063) * (i1 / 3.0), st);
    vec3 c2 = pal(i2, vec3(0.0), vec3(0.094, 0.0, 0.0), vec3(0.22, 0.0, 0.031), vec3(0.376, 0.031, 0.063));
    o = vec4(sqrt(min(c1 * c1 + 0.8 * c2 * c2, vec3(1.0))), 1.0);      // colour math: layers added in linear light (gamma 2)
}
