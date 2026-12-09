// Electro Specter: tight line-by-line blue/white chevrons over most of the screen.
// Narrow calm strips drift across the edges; two parabolic waves, one noise read.
float ps(float u){ float t = 2.0 * fract(u) - 1.0; return 4.0 * t * (abs(t) - 1.0); }
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(vec2(p.x, iResolution.y - p.y) * (180.0 / iResolution.y));
    float row = 2.0 * floor(s.y * 0.5);
    s += vec2(128.0 - 0.5 * iResolution.x * (180.0 / iResolution.y), 0.0) + 0.5;
    float ph = fract(iPhase);
    if (1.0 - ph < 0.0001) ph = 0.0;
    float band = fract(row / 180.0 + 0.045 * ps(ph));
    float tear = smoothstep(0.075, 0.115, band) * (1.0 - smoothstep(0.90, 0.965, band));
    float zig = 1.0 - 4.0 * abs(fract(row * 0.0625 + fract(ph * 7.0)) - 0.5);
    float group = texture2D(iNoise, vec2(floor(row / 16.0) - 5.5, 0.5) / 64.0).g;
    float h = tear * ((16.0 + 6.0 * group) * zig + 5.0 * ps(row / 24.0 + fract(ph * 4.0)));
    float x = floor(s.x + h + 0.5);
    float i = mod(floor(4.0 * fract(x / 16.0)) + floor(32.0 * ph + 0.5), 4.0);
    vec3 c = mix(mix(vec3(0.0, 0.0, 0.031), vec3(0.063, 0.188, 0.565), step(0.5, i)),
                 mix(vec3(0.188, 0.627, 0.878), vec3(0.878, 1.0, 1.0), step(2.5, i)), step(1.5, i));
    o = vec4(c, 1.0);
}
