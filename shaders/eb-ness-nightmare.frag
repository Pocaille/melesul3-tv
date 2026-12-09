// Ness's Nightmare: swaying pink egg-crate loops crossed by vertically bobbing blue ribbons.
// Eight-second loop; five parabolic sines, no noise reads or per-pixel loop.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
vec3 pal(float i, vec3 a, vec3 b, vec3 c, vec3 d){
    return mix(mix(a, b, step(0.5, i)), mix(c, d, step(2.5, i)), step(1.5, i));
}
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(vec2(p.x, iResolution.y - p.y) * (180.0 / iResolution.y));
    s += vec2(128.0 - 0.5 * iResolution.x * (180.0 / iResolution.y), 0.0) + 0.5;
    float ph = fract(iPhase);
    vec2 a = floor(s + vec2(28.0 * ps(s.y / 160.0 + fract(4.0 * ph)) + 128.0 * ph, 0.0) + 0.5) / 128.0;
    float v1 = fract(0.75 * (ps(a.x + 0.25) + ps(a.y + 0.25)) + 3.1);
    float sy = s.y + 18.0 * ps(s.y / 260.0 + fract(6.0 * ph));
    vec2 b = floor(vec2(s.x, sy + 128.0 * ph) + 0.5) / 128.0;
    float v2 = fract(2.0 * (b.y + 0.12 * ps(b.x)));
    float shift = floor(24.0 * ph + 0.5);
    float i = mod(floor(4.0 * v1) + shift, 4.0);
    float j = mod(floor(4.0 * v2) - shift, 4.0);
    vec3 c1 = pal(i, vec3(0.0), vec3(0.376, 0.0, 0.251), vec3(0.753, 0.125, 0.502), vec3(1.0, 0.376, 0.784));
    vec3 c2 = pal(j, vec3(0.0), vec3(0.063, 0.094, 0.282), vec3(0.157, 0.188, 0.627), vec3(0.251, 0.376, 0.878));
    o = vec4(sqrt(min(c1 * c1 + 0.8 * c2 * c2, vec3(1.0))), 1.0);
}
