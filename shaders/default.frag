// MELESUL3.TV default background: soft plasma, one loop = 60 s (iPhase goes 0 to 1).
// Built-in and used by the safe mode. fp16-safe (Mali-450): small values only, motion from iPhase
// with whole cycles, no hash, no exact float comparison.
void mainImage(out vec4 o, in vec2 p){
    vec2 uv = (p - 0.5 * iResolution.xy) / iResolution.y;
    float a = iPhase * 6.2831853;
    vec2 c = 0.35 * vec2(cos(a), sin(2.0 * a));
    float v = sin(uv.x * 5.0 + 2.0 * a)
            + sin(uv.y * 7.0 - a + sin(uv.x * 3.0 + a))
            + sin(length(uv - c) * 9.0 - 3.0 * a);
    vec3 col = 0.5 + 0.5 * cos(v * 1.2 + a + vec3(0.0, 2.1, 4.2));
    col *= vec3(0.95, 0.55, 1.0);
    col *= 1.0 - 0.7 * dot(uv * vec2(0.55, 1.0), uv * vec2(0.55, 1.0));
    o = vec4(col, 1.0);
}
