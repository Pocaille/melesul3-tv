// Master Belch: olive mud blobs stretched and folded by vertical refraction; slow upward drift.
// Eight-second loop; five parabolic sines, two independent noise reads, no per-pixel loop.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
vec4 tex(vec2 c){
    vec2 x = c + 0.5, i = floor(x), f = x - i;
    return texture2D(iNoise, (i - 0.5 + f * f * (3.0 - 2.0 * f)) / 64.0);
}
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(vec2(p.x, iResolution.y - p.y) * (180.0 / iResolution.y));
    s += vec2(128.0 - 0.5 * iResolution.x * (180.0 / iResolution.y), 0.0) + 0.5;
    float ph = fract(iPhase);
    float sy = s.y + 56.0 * ps(s.y / 205.0 + fract(4.0 * ph));
    vec2 u = fract(floor(vec2(s.x, sy + 128.0 * ph) + 0.5) / 128.0);
    // Periodic analytic warp replaces the original integer-hashed, tileable noise octaves.
    vec2 c = vec2(0.9 * ps(u.x) + 0.3 * ps(u.y + 0.25), 0.9 * ps(u.y) + 0.3 * ps(u.x + 0.25));
    float n = 0.65 * tex(c).r + 0.35 * tex(2.0 * c + vec2(6.0, 3.0)).g;
    // Keep the dark outline; split the old broad middle band into brighter cores.
    float v = step(0.50, n) + step(0.57, n) + step(0.64, n);
    float i = mod(v + floor(16.0 * ph + 0.5), 4.0);
    vec3 col = mix(mix(vec3(0.094, 0.125, 0.031), vec3(0.34, 0.43, 0.063), step(0.5, i)),
                   mix(vec3(0.55, 0.63, 0.16), vec3(0.76, 0.80, 0.35), step(2.5, i)), step(1.5, i));
    o = vec4(col, 1.0);
}
