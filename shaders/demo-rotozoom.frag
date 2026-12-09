// rp-demo roto-copper checker idea, no text/backdrop: pink/cyan/gold/violet tiles.
// 180-line grid, nearest. 16 s: 2 rotations, 3 zoom swings, 1 palette turn.
// Three parabolic sines, no texture, native trig or per-pixel loop.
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
    float k = 180.0 / iResolution.y;
    vec2 q = (floor(p * k) + 0.5 - 0.5 * iResolution.xy * k) / 180.0;
    float ph = fract(iPhase), turn = fract(2.0 * ph);
    float cs = ps(turn + 0.25), sn = ps(turn);
    float zoom = 5.0 * (1.7 + 1.1 * ps(3.0 * ph + 0.125));
    vec2 v = vec2(cs * q.x - sn * q.y, sn * q.x + cs * q.y) * zoom;
    vec2 tile = floor(v);
    float checker = step(0.25, fract(0.5 * (tile.x + tile.y)));
    vec3 c = pal(0.25 * (tile.x + 2.0 * tile.y) + ph) * mix(0.12, 1.0, checker);
    o = vec4(floor(c * 7.0 + 0.5) / 7.0, 1.0);
}
