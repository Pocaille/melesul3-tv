// Carbon Dog: ember chevrons, horizontal scanline sway and accelerating diagonal scroll.
// Eight-second loop; two parabolic sines, no texture reads or per-pixel loop.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(vec2(p.x, iResolution.y - p.y) * (180.0 / iResolution.y));
    s += vec2(128.0 - 0.5 * iResolution.x * (180.0 / iResolution.y), 0.0) + 0.5;
    float ph = fract(iPhase);
    float drift = fract(4.0 * (ph - 0.12732 * ps(ph)));
    float h = 16.0 * ps(s.y / 410.0 + fract(8.0 * ph));
    vec2 q = fract(floor(s + vec2(h, 0.0) + 64.0 * drift + 0.5) / 32.0);
    float v = fract(q.y + abs(q.x - 0.5));
    float i = mod(floor(4.0 * v) + floor(16.0 * ph + 0.5), 4.0);
    vec3 c = mix(mix(vec3(0.125, 0.031, 0.0), vec3(0.502, 0.188, 0.0), step(0.5, i)),
                 mix(vec3(0.878, 0.439, 0.0), vec3(1.0, 0.847, 0.251), step(2.5, i)), step(1.5, i));
    o = vec4(c, 1.0);
}
