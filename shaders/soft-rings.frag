// Two soft ring sources whose waves cross, slow colour drift; smooth gradients for the linear filter.
// One loop = 30 s (soft-rings.json): the waves travel 3 and 4 whole periods, the palette turns once.
// 3 trig calls per pixel; fract() before each sin/cos keeps the argument small for fp16.
void mainImage(out vec4 o, in vec2 p){
    vec2 q = (p - 0.5 * iResolution.xy) / iResolution.y;
    float w1 = sin(6.2831853 * fract(length(q - vec2(-0.45, 0.1)) * 2.9 - 3.0 * iPhase));
    float w2 = sin(6.2831853 * fract(length(q - vec2(0.5, -0.15)) * 2.2 - 4.0 * iPhase));
    float v = 0.5 + 0.25 * (w1 + w2);
    vec3 col = 0.5 + 0.5 * cos(6.2831853 * fract(v * 0.6 + iPhase + vec3(0.0, 0.33, 0.67)));
    col *= 0.3 + 0.7 * v;
    o = vec4(col, 1.0);
}
