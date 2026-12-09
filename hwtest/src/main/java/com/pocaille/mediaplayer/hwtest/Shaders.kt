package com.pocaille.mediaplayer.hwtest

/** GLSL ES 1.00 test shaders (GLES 2.0, Mali-450: fragment mediump only). */
object Shaders {
    const val VERTEX = "attribute vec2 aPos; varying vec2 vUv;\n" +
        "void main(){ vUv = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.0, 1.0); }"

    const val HEADER = "precision mediump float;\nuniform vec2 iResolution;\nuniform float iTime;\nvarying vec2 vUv;\n"

    /** Upscale pass for path B: one texture fetch per output pixel. */
    const val BLIT = "precision mediump float;\nuniform sampler2D uTex;\nvarying vec2 vUv;\n" +
        "void main(){ gl_FragColor = texture2D(uTex, vUv); }"

    const val TRIVIAL = """
void main(){
    vec2 uv = gl_FragCoord.xy / iResolution;
    gl_FragColor = vec4(uv, 0.5 + 0.5 * sin(iTime), 1.0);
}"""

    /** Plasma + domain warp, about 14 sin/cos per pixel: an EarthBound-style 2D look. */
    const val MEDIUM = """
void main(){
    vec2 uv = (gl_FragCoord.xy - 0.5 * iResolution) / iResolution.y;
    float a = iTime * 0.10472;
    float v = sin(uv.x * 8.0 + a * 6.0) + sin(uv.y * 8.0 + a * 4.0) + sin((uv.x + uv.y) * 6.0 + a * 2.0);
    vec2 c = uv + 0.5 * vec2(sin(a * 3.0), cos(a * 2.0));
    v += sin(length(c) * 10.0 - a * 8.0);
    vec2 w = uv;
    for (int i = 0; i < 3; i++) {
        w = vec2(w.x + 0.3 * sin(w.y * 3.0 + a * float(i + 1) * 2.0), w.y + 0.3 * cos(w.x * 3.0 - a * 2.0));
    }
    v += sin(w.x * 4.0) * cos(w.y * 4.0);
    vec3 col = 0.5 + 0.5 * cos(6.28318 * (vec3(0.0, 0.33, 0.67) + v * 0.25));
    col *= 0.85 + 0.15 * sin(gl_FragCoord.y * 3.14159);
    gl_FragColor = vec4(col, 1.0);
}"""

    /** Raymarched corridor (48 steps + normal + AO): the crypt-hall / doom64 family. */
    const val HEAVY = """
float map(vec3 p){
    vec3 q = p; q.z = mod(q.z, 4.0) - 2.0;
    float tunnel = 1.6 - max(abs(p.x), abs(p.y) * 1.2);
    float pillar = length(vec2(abs(q.x) - 1.1, q.z)) - 0.25;
    float cube = length(max(abs(q - vec3(0.0, -1.0, 0.0)) - vec3(0.3), 0.0)) - 0.02;
    return min(min(tunnel, pillar), cube);
}
void main(){
    vec2 uv = (gl_FragCoord.xy - 0.5 * iResolution) / iResolution.y;
    vec3 ro = vec3(0.3 * sin(iTime * 0.2094), 0.0, mod(iTime, 4.0));
    vec3 rd = normalize(vec3(uv, 1.2));
    float d = 0.0;
    for (int i = 0; i < 48; i++) {
        float h = map(ro + rd * d);
        if (h < 0.002 * d || d > 30.0) break;
        d += h;
    }
    vec3 p = ro + rd * d;
    vec2 e = vec2(0.01, 0.0);
    vec3 n = normalize(vec3(map(p + e.xyy) - map(p - e.xyy), map(p + e.yxy) - map(p - e.yxy), map(p + e.yyx) - map(p - e.yyx)));
    float dif = max(dot(n, normalize(vec3(0.5, 0.8, -0.3))), 0.0);
    float ao = clamp(map(p + n * 0.2) / 0.2, 0.0, 1.0);
    vec3 col = vec3(0.9, 0.6, 0.4) * (0.2 + 0.8 * dif) * ao;
    col = mix(col, vec3(0.05, 0.02, 0.1), clamp(d / 30.0, 0.0, 1.0));
    gl_FragColor = vec4(col, 1.0);
}"""

    /** Precision capture. Three horizontal bands, top to bottom:
     *  1 = crt-noise.frag hash (big constant 43758.5453) on 4x4 pixel blocks,
     *  2 = same hash on small inputs (block * 0.01),
     *  3 = small-constant hash (mediump-friendly candidate). */
    const val BAND = """
float hashBig(vec2 p){ return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453); }
float hashSmall(vec2 p){ p = mod(p, 64.0); return fract(sin(dot(p, vec2(0.1271, 0.3117))) * 41.37); }
void main(){
    vec2 b = floor(gl_FragCoord.xy / 4.0);
    float y = gl_FragCoord.y / iResolution.y;
    float n;
    if (y > 0.6667) n = hashBig(b);
    else if (y > 0.3333) n = hashBig(b * 0.01);
    else n = hashSmall(b);
    float line = step(abs(fract(y * 3.0) - 0.5), 0.49);
    gl_FragColor = vec4(vec3(n) * line, 1.0);
}"""

    /** Upscale filter capture: 1-pixel checker (left), 1-pixel colour stripes (middle), hard disc (right). */
    const val SCALE = """
void main(){
    vec2 p = floor(gl_FragCoord.xy);
    float x = gl_FragCoord.x / iResolution.x;
    vec3 col;
    if (x < 0.3333) col = vec3(mod(p.x + p.y, 2.0));
    else if (x < 0.6667) { float k = mod(p.x, 3.0); col = vec3(k == 0.0 ? 1.0 : 0.0, k == 1.0 ? 1.0 : 0.0, k == 2.0 ? 1.0 : 0.0); }
    else { vec2 c = gl_FragCoord.xy - vec2(0.8333, 0.5) * iResolution; col = vec3(1.0, 0.8, 0.2) * step(length(c), iResolution.y * 0.3); }
    gl_FragColor = vec4(col, 1.0);
}"""

    fun byName(n: String): String = when (n) {
        "trivial" -> TRIVIAL
        "medium" -> MEDIUM
        "heavy" -> HEAVY
        "band" -> BAND
        "scale" -> SCALE
        else -> TRIVIAL
    }
}
