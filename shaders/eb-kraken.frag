// Kraken: deep blue diamonds, vertical refraction, diagonal drift and rising pale squares.
// Eight-second loop; two parabolic sines, one noise read, no per-pixel loop.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
vec3 pal(float i, vec3 a, vec3 b, vec3 c, vec3 d){
    return mix(mix(a, b, step(0.5, i)), mix(c, d, step(2.5, i)), step(1.5, i));
}
void mainImage(out vec4 o, in vec2 p){
    // Fixed 180-line SNES grid, including the fractional 1.5x scale at 480x270; y points down.
    vec2 s = floor(vec2(p.x, iResolution.y - p.y) * (180.0 / iResolution.y));
    s += vec2(128.0 - 0.5 * iResolution.x * (180.0 / iResolution.y), 0.0) + 0.5;
    float ph = fract(iPhase);
    float sy = s.y + 16.0 * ps(s.y / 410.0 + fract(8.0 * ph));
    vec2 q = fract(floor(vec2(s.x, sy) + 64.0 * fract(ph * vec2(2.0, 3.0)) + 0.5) / 64.0);
    float v = fract(2.0 * (abs(q.x - 0.5) + abs(q.y - 0.5)));
    float shift = floor(16.0 * ph + 0.5);
    float i = mod(floor(4.0 * v) + shift, 4.0);
    vec3 c1 = pal(i, vec3(0.0, 0.031, 0.094), vec3(0.0, 0.125, 0.345), vec3(0.031, 0.314, 0.596), vec3(0.220, 0.596, 0.847));
    vec2 b = fract(floor(s + vec2(8.0 * ps(s.y / 205.0 + fract(8.0 * ph)), 64.0 * fract(-6.0 * ph)) + 0.5) / 64.0) * 4.0;
    vec4 r = texture2D(iNoise, (floor(b) + 0.5) / 64.0);
    vec2 l = fract(b) * 16.0 - floor(r.rg * 9.0);
    float size = 4.0 + floor(r.b * 3.0);
    float mask = step(0.0, l.x) * step(0.0, l.y) * (1.0 - step(size, max(l.x, l.y))) * (1.0 - step(0.7, r.a));
    float j = mod(1.0 + floor(r.b * 2.99) - shift, 4.0);
    vec3 c2 = pal(j, vec3(0.0), vec3(0.031, 0.157, 0.220), vec3(0.094, 0.439, 0.533), vec3(0.588, 0.925, 1.0));
    o = vec4(sqrt(min(c1 * c1 + 0.7 * mask * c2 * c2, vec3(1.0))), 1.0);
}
