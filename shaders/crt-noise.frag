// Procedural noise + scanlines + horizontal drift. Light, written for the Mali-450 (fp16 everywhere).
// Loops over 60 s through iPhase (whole cycles). The hash uses small constants: the classic
// fract(sin(x) * 43758.5453) gives black on the box (measured in T0, HWTEST.md).
float hash(vec2 p){ p = mod(p, 64.0); return fract(sin(dot(p, vec2(0.1271, 0.3117))) * 41.37); }

void mainImage(out vec4 o, in vec2 p){
    vec2 uv = p / iResolution.xy;
    float a = iPhase * 6.2831853;

    // a few rows shift sideways (analog tremble), 12 random draws per second
    float row = floor(p.y);
    float jolt = step(0.97, hash(vec2(row, floor(iPhase * 720.0))));
    uv.x += 0.004 * sin(mod(row, 64.0) * 0.7 + fract(iPhase * 57.0) * 6.2831853) * jolt;

    // 4x4 pixel block noise, 24 draws per second
    float n = hash(floor(p / 4.0) + vec2(floor(iPhase * 1440.0)));
    float base = 0.5 + 0.5 * sin(uv.x * 10.0 + 7.0 * a + sin(uv.y * 6.0 + 4.0 * a));

    vec3 col = vec3(base * 0.9, base * 0.4 + n * 0.2, base + n * 0.3);

    // scanlines: gl_FragCoord.y = row + 0.5, so fract(p.y * 0.5) is 0.25 or 0.75 (no equality test)
    col *= 0.75 + 0.25 * step(0.5, fract(p.y * 0.5));
    // vignette
    vec2 q = uv - 0.5;
    col *= 1.0 - dot(q, q) * 1.2;
    o = vec4(col, 1.0);
}
