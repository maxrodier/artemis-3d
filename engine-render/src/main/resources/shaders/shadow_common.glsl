// Shared cascaded-shadow sampling. The including shader must declare shadowMap0..3
// and the common CameraUBO as `ubo`.

// Tent-weighted comparison PCF over 4x4 texels. The weights are continuous in uv, so edges ramp instead of
// stepping. Gather plus manual compare avoids relying on linear filtering of the depth format.
float shadowTaps(sampler2D sm, vec2 uv, float depth) {
    vec2 size = vec2(textureSize(sm, 0));
    vec2 pos = uv * size - 0.5;
    vec2 base = floor(pos);
    vec2 f = pos - base;
    vec4 wx = vec4(1.0 - f.x, 2.0 - f.x, 1.0 + f.x, f.x);
    vec4 wy = vec4(1.0 - f.y, 2.0 - f.y, 1.0 + f.y, f.y);
    float lit = 0.0;
    for (int y = 0; y < 2; y++) {
        for (int x = 0; x < 2; x++) {
            // gather order: (0,1), (1,1), (1,0), (0,0)
            vec4 d = textureGather(sm, (base + vec2(x, y) * 2.0) / size);
            vec2 u = vec2(wx[x * 2], wx[x * 2 + 1]);
            vec2 v = vec2(wy[y * 2], wy[y * 2 + 1]);
            lit += dot(step(vec4(depth), d), vec4(u.x * v.y, u.y * v.y, u.y * v.x, u.x * v.x));
        }
    }
    return lit / 16.0;
}

// Returns -1 when the point is outside this cascade's valid shadow volume.
float cascadeShadowValue(int c, vec3 wp, vec3 n) {
    vec3 p = wp + n * ubo.shadow[17][c] * 1.5; // normal-offset bias
    mat4 m = mat4(ubo.shadow[c * 4], ubo.shadow[c * 4 + 1], ubo.shadow[c * 4 + 2], ubo.shadow[c * 4 + 3]);
    vec4 ls = m * vec4(p, 1.0);
    vec2 uv = ls.xy * 0.5 + 0.5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0))) || ls.z < 0.0 || ls.z > 1.0) return -1.0;
    float ndlS = max(dot(n, normalize(ubo.sunDir.xyz)), 0.0);
    float depth = ls.z - (ubo.shadow[18][c] + ubo.shadow[19][c] * (1.0 - ndlS));
    if (c == 0) return shadowTaps(shadowMap0, uv, depth);
    if (c == 1) return shadowTaps(shadowMap1, uv, depth);
    return c == 2 ? shadowTaps(shadowMap2, uv, depth) : shadowTaps(shadowMap3, uv, depth);
}

// -Dartemis.shadowDebugCascades=true: tints surfaces red / green / blue / yellow by the sun cascade that covers them.
vec3 cascadeTint(vec3 wp) {
    if (ubo.shadow[20].y < 0.5) return vec3(1.0);
    float vz = -(ubo.view * vec4(wp, 1.0)).z;
    vec4 splits = ubo.shadow[16];
    if (vz < splits.x) return vec3(1.0, 0.4, 0.4);
    if (vz < splits.y) return vec3(0.4, 1.0, 0.4);
    if (vz < splits.z) return vec3(0.4, 0.4, 1.0);
    return vz < splits.w ? vec3(1.0, 1.0, 0.4) : vec3(1.0);
}

// returns 1 = fully lit, 0 = fully shadowed. Adjacent cascades are blended over the
// outer 15% of the inner cascade; if an update-stale inner cascade does not cover the
// point, the next coarser cascade is used instead of treating the point as fully lit.
float sunShadow(vec3 wp, vec3 n) {
    if (ubo.shadow[20].x < 0.5) return 1.0;
    float vz = -(ubo.view * vec4(wp, 1.0)).z;
    vec4 splits = ubo.shadow[16];
    int c = 0;
    while (c < 4 && vz >= splits[c]) c++;
    if (c == 4) return 1.0;

    float primary = cascadeShadowValue(c, wp, n);
    float cascadeNear = c == 0 ? 1.0 : splits[c - 1];
    float cascadeFar = splits[c];
    float blend = c < 3
        ? smoothstep(mix(cascadeNear, cascadeFar, 0.85), cascadeFar, vz)
        : 0.0;

    float next = -1.0;
    if (c < 3 && (blend > 0.001 || primary < 0.0)) {
        next = cascadeShadowValue(c + 1, wp, n);
    }
    if (next < 0.0) next = 1.0;
    if (primary < 0.0) primary = next;

    float s = mix(primary, next, blend);
    if (c == 3) {
        float fade = smoothstep(splits.w * 0.85, splits.w, vz);
        s = mix(s, 1.0, fade);
    }
    return s;
}
