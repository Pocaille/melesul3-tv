// Starman Deluxe: purple / teal / gold diamonds pulled in opposite directions on alternate rows.
// Eight-second loop; one parabolic sine, no texture reads or per-pixel loop.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(vec2(p.x, iResolution.y - p.y) * (180.0 / iResolution.y));
    float parity = 1.0 - 2.0 * mod(s.y, 2.0);
    s += vec2(128.0 - 0.5 * iResolution.x * (180.0 / iResolution.y), 0.0) + 0.5;
    float ph = fract(iPhase);
    float h = 20.0 * parity * ps(s.y / 205.0 + fract(8.0 * ph));
    vec2 q = fract(floor(s + vec2(h + 64.0 * ph, 0.0) + 0.5) / 64.0);
    float v = fract(2.0 * (abs(q.x - 0.5) + abs(q.y - 0.5)));
    float i = mod(floor(4.0 * v) + floor(32.0 * ph + 0.5), 4.0);
    vec3 c = mix(mix(vec3(0.039, 0.0, 0.094), vec3(0.251, 0.094, 0.439), step(0.5, i)),
                 mix(vec3(0.063, 0.471, 0.439), vec3(0.910, 0.753, 0.314), step(2.5, i)), step(1.5, i));
    o = vec4(c, 1.0);
}
