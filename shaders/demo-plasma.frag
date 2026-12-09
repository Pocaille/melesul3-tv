// rp-demo pc-plasma: four crossing waves and a moving ring centre, pink/cyan/gold/violet.
// 16 s loop: whole cycles only. Seven parabolic sines, no textures or native trig.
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
    vec2 q = (p / iResolution.y - 0.5 * iResolution.xy / iResolution.y) * (3.0 / 1.4);
    float ph = fract(iPhase);
    float a = fract(2.0 * ph), b = fract(3.0 * ph), c = fract(5.0 * ph);
    vec2 centre = 0.7 * vec2(ps(a + 0.25), ps(b));
    float v = ps(0.50 * q.x + a) + ps(0.37 * q.y - b)
            + ps(0.31 * (q.x + q.y) + c) + ps(0.80 * length(q - centre) - b);
    float shade = 0.75 + 0.25 * ps(0.21 * (q.x - q.y) - c);
    vec3 col = pal(0.16 * v + ph) * shade;
    // Eight display levels retain the old PC palette bands at the 640x360 step.
    o = vec4(floor(clamp(col, 0.0, 1.0) * 7.0 + 0.5) / 7.0, 1.0);
}
