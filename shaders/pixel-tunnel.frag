// Pixel-art tunnel made for 320x180 (pixel-tunnel.json: filter nearest, maxStep 320x180).
// Checker rings fly towards the viewer, 4-colour palette, 2x2 ordered dither. One loop = 20 s:
// the rings advance 10 whole rows, the tunnel twists once. fp16-safe: fract() keeps values small,
// steps never compare a float with an exact value.
void mainImage(out vec4 o, in vec2 p){
    vec2 q = (p - 0.5 * iResolution.xy) / iResolution.y;
    float r = max(length(q), 0.03);
    float u = 0.25 / r + 2.0 * fract(iPhase * 5.0);
    float v = 12.0 * fract(atan(q.y, q.x) / 6.2831853 + iPhase);
    float checker = step(0.25, fract((floor(u) + floor(v)) * 0.5));
    float shade = clamp(r * 2.4, 0.0, 1.0);
    // 2x2 Bayer threshold: 0, 2 / 3, 1 (quarters)
    float bx = step(0.25, fract(floor(p.x) * 0.5));
    float by = step(0.25, fract(floor(p.y) * 0.5));
    float bayer = (2.0 * bx + 3.0 * by - 4.0 * bx * by) * 0.25 - 0.375;
    float level = clamp((0.25 + 0.5 * checker) * shade + 0.25 * shade, 0.0, 1.0);
    float i = floor(level * 3.0 + 0.5 + bayer * 0.9);
    vec3 c0 = vec3(0.05, 0.02, 0.12), c1 = vec3(0.35, 0.1, 0.45);
    vec3 c2 = vec3(0.95, 0.35, 0.45), c3 = vec3(1.0, 0.9, 0.55);
    vec3 col = mix(mix(c0, c1, step(0.5, i)), mix(c2, c3, step(2.5, i)), step(1.5, i));
    o = vec4(col, 1.0);
}
