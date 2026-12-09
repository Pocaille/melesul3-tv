// Mani Mani: stationary four-lobed rings; only the red / gold / green / blue palette rotates.
// Eight-second loop; normalized geometry avoids fp16 overflow in squared distances.
void mainImage(out vec4 o, in vec2 p){
    vec2 s = floor(vec2(p.x, iResolution.y - p.y) * (180.0 / iResolution.y));
    s += vec2(128.0 - 0.5 * iResolution.x * (180.0 / iResolution.y), 0.0) + 0.5;
    vec2 d = fract(floor(s + 0.5) / 64.0) - 0.5;
    float rr = dot(d, d);
    float c2 = (d.x * d.x - d.y * d.y) / max(rr, 0.0001);
    float v = fract(3.0 * sqrt(rr) * (1.0 + 0.18 * (2.0 * c2 * c2 - 1.0)));
    float i = mod(floor(4.0 * v) + floor(56.0 * fract(iPhase) + 0.5), 4.0);
    vec3 c = mix(mix(vec3(0.816, 0.125, 0.125), vec3(0.941, 0.659, 0.0), step(0.5, i)),
                 mix(vec3(0.188, 0.690, 0.251), vec3(0.125, 0.314, 0.878), step(2.5, i)), step(1.5, i));
    o = vec4(c, 1.0);
}
