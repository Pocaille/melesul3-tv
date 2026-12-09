// rp-demo fire-only: rising noise, height threshold, black/red/orange/yellow flat colours.
// No feedback. 16 s, 5 upward noise passes. Two independent reads, no trig or loop.
// Crossfade two 16-texel-offset strips: seamless upward travel with |uv| < 0.30.
void mainImage(out vec4 o, in vec2 p){
    float k = 180.0 / iResolution.y;
    vec2 s = (floor(p * k) + 0.5) / 180.0;
    float x = s.x - 0.5 * iResolution.x / iResolution.y;
    float ph = fract(iPhase), t = fract(5.0 * ph);
    vec2 c = vec2(x * 10.0, (s.y - 0.5) * 5.0 - 16.0 * t);
    float a = texture2D(iNoise, c / 64.0).r;
    float b = texture2D(iNoise, (c + vec2(0.0, 16.0)) / 64.0).r;
    float n = mix(a, b, t * t * (3.0 - 2.0 * t));
    float h = 1.0 - s.y;
    float heat = clamp(h * (0.35 + 1.6 * n) + 0.15 * h * h - 0.18, 0.0, 1.0);
    vec3 low = mix(vec3(0.0), vec3(0.8, 0.02, 0.0), step(0.12, heat));
    vec3 hot = mix(vec3(1.0, 0.30, 0.0), vec3(1.0, 0.90, 0.15), step(0.70, heat));
    o = vec4(mix(low, hot, step(0.40, heat)), 1.0);
}
