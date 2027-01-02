// Shared cascaded-shadow sampling. The including shader must declare shadowMap0..2
// and the common CameraUBO as `ubo`.

float shadowTaps(sampler2D sm, vec2 uv, float depth) {
    ivec2 size = textureSize(sm, 0);
    ivec2 base = ivec2(floor(uv * vec2(size)));
    float lit = 0.0;
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            float d = texelFetch(sm, clamp(base + ivec2(x, y), ivec2(0), size - 1), 0).r;
            lit += depth <= d ? 1.0 : 0.0;
        }
    }
    return lit / 9.0;
}

// Returns -1 when the point is outside this cascade's valid shadow volume.
float cascadeShadowValue(int c, vec3 wp, vec3 n) {
    float texel = c == 0 ? ubo.shadow[13].x : (c == 1 ? ubo.shadow[13].y : ubo.shadow[13].z);
    vec3 p = wp + n * texel * 1.5; // normal-offset bias
    mat4 m = c == 0
        ? mat4(ubo.shadow[0], ubo.shadow[1], ubo.shadow[2], ubo.shadow[3])
        : (c == 1
            ? mat4(ubo.shadow[4], ubo.shadow[5], ubo.shadow[6], ubo.shadow[7])
            : mat4(ubo.shadow[8], ubo.shadow[9], ubo.shadow[10], ubo.shadow[11]));
    vec4 ls = m * vec4(p, 1.0);
    vec2 uv = ls.xy * 0.5 + 0.5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0))) || ls.z < 0.0 || ls.z > 1.0) return -1.0;
    float ndlS = max(dot(n, normalize(ubo.sunDir.xyz)), 0.0);
    float constantBias = c == 0 ? ubo.shadow[14].x : (c == 1 ? ubo.shadow[14].y : ubo.shadow[14].z);
    float slopeBias = c == 0 ? ubo.shadow[15].x : (c == 1 ? ubo.shadow[15].y : ubo.shadow[15].z);
    float depth = ls.z - (constantBias + slopeBias * (1.0 - ndlS));
    return c == 0 ? shadowTaps(shadowMap0, uv, depth)
        : (c == 1 ? shadowTaps(shadowMap1, uv, depth) : shadowTaps(shadowMap2, uv, depth));
}

// returns 1 = fully lit, 0 = fully shadowed. Adjacent cascades are blended over the
// outer 15% of the inner cascade; if an update-stale inner cascade does not cover the
// point, the next coarser cascade is used instead of treating the point as fully lit.
float sunShadow(vec3 wp, vec3 n) {
    if (ubo.shadow[12].w < 0.5) return 1.0;
    float vz = -(ubo.view * vec4(wp, 1.0)).z;
    int c;
    if (vz < ubo.shadow[12].x) c = 0;
    else if (vz < ubo.shadow[12].y) c = 1;
    else if (vz < ubo.shadow[12].z) c = 2;
    else return 1.0;

    float primary = cascadeShadowValue(c, wp, n);
    float cascadeNear = c == 0 ? 1.0 : (c == 1 ? ubo.shadow[12].x : ubo.shadow[12].y);
    float cascadeFar = c == 0 ? ubo.shadow[12].x : (c == 1 ? ubo.shadow[12].y : ubo.shadow[12].z);
    float blend = c < 2
        ? smoothstep(mix(cascadeNear, cascadeFar, 0.85), cascadeFar, vz)
        : 0.0;

    float next = -1.0;
    if (c < 2 && (blend > 0.001 || primary < 0.0)) {
        next = cascadeShadowValue(c + 1, wp, n);
    }
    if (next < 0.0) next = 1.0;
    if (primary < 0.0) primary = next;

    float s = mix(primary, next, blend);
    if (c == 2) {
        float fade = smoothstep(ubo.shadow[12].z * 0.85, ubo.shadow[12].z, vz);
        s = mix(s, 1.0, fade);
    }
    return s;
}
