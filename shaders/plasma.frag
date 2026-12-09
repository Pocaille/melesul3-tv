// Simple plasma, one loop = 60 s: motion from iPhase (0 to 1) with whole cycles, fp16-safe.
void mainImage(out vec4 o, in vec2 p){
    vec2 uv = (p - 0.5 * iResolution.xy) / iResolution.y;
    float a = iPhase * 6.2831853;
    float v = sin(uv.x * 8.0 + a * 6.0) + sin(uv.y * 8.0 + a * 4.0)
            + sin((uv.x + uv.y) * 6.0 + a * 2.0);
    o = vec4(0.5 + 0.5 * sin(vec3(v, v + 2.1, v + 4.2)), 1.0);
}
