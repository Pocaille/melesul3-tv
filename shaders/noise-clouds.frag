// Drifting dusk clouds from the 64x64 noise texture of the app (iNoise, repeat + linear).
// Two octaves, one texture read each (no dependent read). One loop = 40 s (noise-clouds.json):
// each octave scrolls by whole turns of the texture, so phase 0 = phase 1. fract() keeps the
// coordinates small for fp16 (Mali-450).
void mainImage(out vec4 o, in vec2 p){
    vec2 uv = p / iResolution.y;
    float n1 = texture2D(iNoise, uv * 0.35 + vec2(iPhase, 0.0)).r;
    float n2 = texture2D(iNoise, uv * 0.9 + fract(vec2(-2.0, 1.0) * iPhase)).g;
    float c = smoothstep(0.35, 0.85, n1 * 0.7 + n2 * 0.3);
    float h = p.y / iResolution.y;
    vec3 sky = mix(vec3(0.95, 0.45, 0.35), vec3(0.12, 0.08, 0.32), h);
    vec3 col = mix(sky, vec3(1.0, 0.86, 0.8), c * (0.35 + 0.55 * h));
    o = vec4(col, 1.0);
}
