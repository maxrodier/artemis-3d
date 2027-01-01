#version 450
#extension GL_GOOGLE_include_directive : require

// Deferred lighting resolve (subpass 1): reads the G-buffer as input attachments,
// reconstructs world position from depth and applies the same lighting/zone/fog
// model as the forward world.frag. Sky pixels (depth == 1) are left at the clear colour.

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 sunDir;
    vec4 sunColor;
    vec4 camPos;
    vec4 fogColor;
    vec4 fogParams;      // x fogStart, y fogEnd, z viewport width, w viewport height
    vec4 zones[588];
    // sun cascades: [0..11] 3 x mat4 (columns), [12] split far distances xyz + shadows-enabled w,
    // [13] world size of one shadow texel per cascade
    vec4 shadow[14];
    vec4 env[10];         // [4] rain,snow,wetness,snowCover [5] overcast,overcastScale,wind xy [6] indoor; [0] sky ambient rgb + baked-light scale, [1] ground ambient rgb,
                         // [2] sky panorama A, B, blend, mode (0 off, 1 panorama, 2 procedural, 3 atmosphere), [3] azimuth offsets A/B, exposures A/B
                         // [7] sun dir xyz (unclamped), daylight  [8] moon dir  [9] sun angular radius (rad), sky exposure, per-pixel sky fog flag
} ubo;

layout(set = 0, binding = 8)  uniform sampler2D sky0;
layout(set = 0, binding = 9)  uniform sampler2D sky1;
layout(set = 0, binding = 10) uniform sampler2D sky2;
layout(set = 0, binding = 11) uniform sampler2D sky3;
layout(set = 0, binding = 12) uniform sampler2D sky4;
layout(set = 0, binding = 13) uniform sampler2D sky5;
layout(set = 0, binding = 14) uniform sampler2D sky6;
layout(set = 0, binding = 16) uniform sampler2D sky7; // overcast

#define SKYSTATE_BINDING 18
#define SKYSTATE_FOG
#define SKYVIEW_BINDING 17
#include "skystate.glsl"

// authored point lights near the camera: header.x = count, then (pos xyz, radius), (rgb, intensity) per light
layout(std430, set = 0, binding = 15) readonly buffer LocalLights {
    vec4 header;
    vec4 data[];
} lights;

vec3 localLightDiffuse(vec3 wp, vec3 n) {
    vec3 sum = vec3(0.0);
    int cnt = int(lights.header.x);
    float t = ubo.camPos.w;
    for (int i = 0; i < cnt; i++) {
        vec4 pr = lights.data[2 * i];
        vec3 L = pr.xyz - wp;
        float d2 = dot(L, L);
        float r2 = pr.w * pr.w;
        if (d2 >= r2) continue;
        float x = d2 / r2;
        float att = (1.0 - x * x);
        att = att * att / (d2 + 1.0);
        vec4 ci = lights.data[2 * i + 1];
        float ph = dot(pr.xyz, vec3(12.9898, 78.233, 37.719));
        float flick = 1.0 + 0.12 * sin(t * 8.0 + ph) * sin(t * 3.1 + ph * 1.7);
        float ndl = max(dot(n, L * inversesqrt(d2 + 1e-6)), 0.0);
        sum += ci.rgb * ci.w * att * ndl * flick;
    }
    return sum;
}

vec3 skySample(int i, vec2 uv) {
    if (i == 0) return texture(sky0, uv).rgb;
    if (i == 1) return texture(sky1, uv).rgb;
    if (i == 2) return texture(sky2, uv).rgb;
    if (i == 3) return texture(sky3, uv).rgb;
    if (i == 4) return texture(sky4, uv).rgb;
    if (i == 5) return texture(sky5, uv).rgb;
    return texture(sky6, uv).rgb;
}

float hash13(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}

vec3 hash33(vec3 p) {
    p = fract(p * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.xxy + p.yxx) * p.zyx);
}

float vnoise(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    float n000 = hash13(i);
    float n100 = hash13(i + vec3(1.0, 0.0, 0.0));
    float n010 = hash13(i + vec3(0.0, 1.0, 0.0));
    float n110 = hash13(i + vec3(1.0, 1.0, 0.0));
    float n001 = hash13(i + vec3(0.0, 0.0, 1.0));
    float n101 = hash13(i + vec3(1.0, 0.0, 1.0));
    float n011 = hash13(i + vec3(0.0, 1.0, 1.0));
    float n111 = hash13(i + vec3(1.0));
    return mix(mix(mix(n000, n100, f.x), mix(n010, n110, f.x), f.y),
               mix(mix(n001, n101, f.x), mix(n011, n111, f.x), f.y), f.z);
}

float fbm(vec3 p) {
    float a = 0.55;
    float n = 0.0;
    for (int i = 0; i < 4; i++) {
        n += vnoise(p) * a;
        p = p * 2.17 + vec3(19.7, 7.3, 5.1);
        a *= 0.5;
    }
    return n;
}

// Skyrim-inspired procedural sky dome: a time-of-day gradient, sun and moon discs,
// stars at night, and two noise-shaped cloud layers driven by weather wind/overcast.
vec3 proceduralSky(vec3 dir) {
    const float PI = 3.14159265;
    dir = normalize(dir);
    vec3 sunDir = normalize(ubo.env[7].xyz);
    vec3 moonDir = normalize(ubo.env[8].xyz);
    float daylight = clamp(ubo.env[7].w, 0.0, 1.0);
    float day = smoothstep(-0.06, 0.20, sunDir.z);
    float dusk = smoothstep(-0.10, 0.02, sunDir.z) * (1.0 - smoothstep(0.10, 0.34, sunDir.z));
    float oc = clamp(ubo.env[5].x, 0.0, 1.0);

    vec3 zenithDay = vec3(0.11, 0.28, 0.68);
    vec3 horizonDay = vec3(0.55, 0.68, 0.86);
    vec3 zenithNight = vec3(0.0015, 0.0030, 0.010);
    vec3 horizonNight = vec3(0.008, 0.012, 0.028);
    vec3 zenith = mix(zenithNight, zenithDay, day);
    vec3 horizon = mix(horizonNight, horizonDay, day);

    vec2 hd = normalize(dir.xy + vec2(1e-5, 0.0));
    vec2 hs = normalize(sunDir.xy + vec2(1e-5, 0.0));
    float sunSide = pow(max(dot(hd, hs), 0.0), 2.0);
    horizon += vec3(0.72, 0.24, 0.055) * sunSide * dusk * (1.0 - oc * 0.65);

    float up = smoothstep(-0.05, 0.58, dir.z);
    vec3 sky = mix(horizon, zenith, up);
    if (dir.z < 0.0) sky *= 1.0 + dir.z * 2.5;

    float sd = max(dot(dir, sunDir), 0.0);
    float sunVisible = smoothstep(-0.035, 0.015, sunDir.z) * (1.0 - oc * 0.92);
    float sunDisc = smoothstep(0.99988, 0.999985, sd);
    float sunGlow = pow(sd, 700.0) * 2.2 + pow(sd, 48.0) * 0.22 * (0.3 + dusk);
    vec3 sunCol = normalize(max(ubo.sunColor.rgb, vec3(0.01))) * vec3(1.0, 0.82, 0.58);
    sky += sunCol * (sunDisc * 24.0 + sunGlow) * sunVisible;

    float md = max(dot(dir, moonDir), 0.0);
    float night = 1.0 - smoothstep(-0.04, 0.12, sunDir.z);
    float moonDisc = smoothstep(0.99986, 0.999975, md);
    float moonNoise = 0.72 + 0.28 * vnoise(dir * 120.0);
    sky += vec3(0.55, 0.66, 0.88) * moonDisc * moonNoise * 1.8 * night * (1.0 - oc * 0.9);
    sky += vec3(0.12, 0.18, 0.32) * pow(md, 260.0) * 0.35 * night * (1.0 - oc * 0.75);

    if (night > 0.01 && dir.z > 0.015) {
        vec3 sp = dir * 115.0;
        vec3 cell = floor(sp);
        vec3 fp = fract(sp);
        float h = hash13(cell);
        vec3 starPos = 0.18 + 0.64 * hash33(cell + 7.31);
        float d = length(fp - starPos);
        float star = (1.0 - smoothstep(0.0, 0.085, d)) * step(0.9925, h);
        float twinkle = 0.72 + 0.28 * sin(ubo.camPos.w * (1.5 + h * 4.0) + h * 41.0);
        sky += vec3(0.72, 0.82, 1.0) * star * twinkle * 3.0 * night * smoothstep(0.03, 0.20, dir.z) * (1.0 - oc);
    }

    if (dir.z > 0.01) {
        vec2 wind = ubo.env[5].zw;
        float t = ubo.camPos.w;
        vec2 cp = dir.xy / max(dir.z + 0.20, 0.10);
        float n1 = fbm(vec3(cp * 0.62 + wind * t * 0.006, 4.7));
        float n2 = fbm(vec3(cp * 1.45 - wind.yx * t * 0.010 + 17.0, 9.2));
        float cover1 = smoothstep(0.60 - oc * 0.24, 0.84 - oc * 0.10, n1);
        float cover2 = smoothstep(0.66 - oc * 0.18, 0.90 - oc * 0.08, n2) * 0.55;
        float clouds = clamp(cover1 + cover2, 0.0, 1.0) * smoothstep(0.025, 0.18, dir.z);
        clouds = max(clouds, oc * 0.72 * smoothstep(0.015, 0.14, dir.z));
        float shade = clamp(n1 * 0.8 + n2 * 0.35, 0.0, 1.0);
        vec3 cloudBright = mix(vec3(0.018, 0.024, 0.045), vec3(0.88, 0.91, 0.96), daylight);
        vec3 cloudDark = mix(vec3(0.004, 0.006, 0.015), vec3(0.24, 0.29, 0.37), daylight);
        cloudBright += vec3(0.42, 0.15, 0.045) * sunSide * dusk * (1.0 - oc * 0.55);
        vec3 cloudCol = mix(cloudBright, cloudDark, shade * (0.35 + 0.65 * oc));
        sky = mix(sky, cloudCol, clouds * (0.72 + 0.24 * oc));
    }
    return max(sky, vec3(0.0));
}

vec3 sunDiskRadiance(vec3 dir) {
    vec3 sd = normalize(ubo.env[7].xyz);
    float rad = ubo.env[9].x;
    if (dot(dir, sd) < cos(rad * 1.5)) return vec3(0.0);
    float angle = 2.0 * asin(clamp(0.5 * length(dir - sd), 0.0, 1.0));
    float disk = clamp((rad - angle) / (rad * 0.5) + 0.5, 0.0, 1.0);          // antialiased edge
    float mu = sqrt(clamp(1.0 - angle * angle / (rad * rad), 0.0, 1.0));
    return skyState.v[4].rgb * disk * (1.0 - 0.6 * (1.0 - mu));                // linear limb darkening
}

// moon disc, halo and stars exactly as in proceduralSky (copied, proceduralSky itself is unchanged)
vec3 nightSkyLayer(vec3 dir) {
    dir = normalize(dir);
    vec3 sunDir = normalize(ubo.env[7].xyz);
    vec3 moonDir = normalize(ubo.env[8].xyz);
    vec3 sky = vec3(0.0);
    float md = max(dot(dir, moonDir), 0.0);
    float night = 1.0 - smoothstep(-0.04, 0.12, sunDir.z);
    float moonDisc = smoothstep(0.99986, 0.999975, md);
    float moonNoise = 0.72 + 0.28 * vnoise(dir * 120.0);
    sky += vec3(0.55, 0.66, 0.88) * moonDisc * moonNoise * 1.8 * night;
    sky += vec3(0.12, 0.18, 0.32) * pow(md, 260.0) * 0.35 * night;
    if (night > 0.01 && dir.z > 0.015) {
        vec3 sp = dir * 115.0;
        vec3 cell = floor(sp);
        vec3 fp = fract(sp);
        float h = hash13(cell);
        vec3 starPos = 0.18 + 0.64 * hash33(cell + 7.31);
        float d = length(fp - starPos);
        float star = (1.0 - smoothstep(0.0, 0.085, d)) * step(0.9925, h);
        float twinkle = 0.72 + 0.28 * sin(ubo.camPos.w * (1.5 + h * 4.0) + h * 41.0);
        sky += vec3(0.72, 0.82, 1.0) * star * twinkle * 3.0 * night * smoothstep(0.03, 0.20, dir.z);
    }
    return sky;
}

// Fair-weather cumulus: a raymarched cloud slab (flat bases, rounded tops) lit by the sun through a few light taps
// (Beer transmittance + forward-scattering phase) plus sky ambient. Radiance is in surface units (albedo * light).
const float CLOUD_BASE = 1100.0, CLOUD_TOP = 1900.0;

float cloudShape(vec3 p, float coverage, bool detail) {
    float h = clamp((p.z - CLOUD_BASE) / (CLOUD_TOP - CLOUD_BASE), 0.0, 1.0);
    float profile = smoothstep(0.0, 0.10, h) * (1.0 - smoothstep(0.40, 1.0, h));

    // Adanos' clouds use a true 3D Perlin-Worley shape texture. The previous
    // horizontal-only field extruded every cloud vertically, which read as
    // blue/white stripes from below. This is a lighter analytic approximation:
    // patchy kilometre-scale weather, fully 3D billows, then high-frequency
    // erosion at the edge. The vertical scale is intentionally finer than the
    // horizontal scale so tops and bottoms are rounded instead of cylindrical.
    float weather = fbm(vec3(p.xy * 0.00022, 0.37));
    float localCoverage = coverage - (weather - 0.5) * 0.28;
    vec3 shapeAt = vec3(p.xy * 0.00135, p.z * 0.0032);
    float large = fbm(vec3(p.xy * 0.00048, p.z * 0.0011) + vec3(11.3, 4.7, 2.1));
    float billow = fbm(shapeAt + vec3(1.7, 5.1, 8.3));
    float base = large * 0.46 + billow * 0.54;
    float d = clamp((base - localCoverage) * 4.2, 0.0, 1.0) * profile;
    if (detail && d > 0.0) {
        float e = vnoise(p * 0.0065 + vec3(0.0, 0.0, 9.1)) * 0.68 + vnoise(p * 0.0160) * 0.32;
        d = clamp(d - (1.0 - d) * 0.50 * (1.0 - e) - 0.025, 0.0, 1.0);
        d = smoothstep(0.08, 0.42, d);
    }
    return d;
}

vec4 cumulusClouds(vec3 dir) {
    if (dir.z < 0.02) return vec4(0.0, 0.0, 0.0, 1.0);
    float camZ = ubo.camPos.z;
    float t0 = max((CLOUD_BASE - camZ) / dir.z, 0.0), t1 = (CLOUD_TOP - camZ) / dir.z;
    if (t1 <= t0) return vec4(0.0, 0.0, 0.0, 1.0);
    const int STEPS = 14;
    float dt = (t1 - t0) / float(STEPS);
    float coverage = 0.52 - 0.22 * clamp(ubo.env[5].x, 0.0, 1.0);
    vec2 wind = vec2(9.0, 3.0) * ubo.camPos.w;
    vec3 sunDir = normalize(ubo.env[7].xyz);
    vec3 sunL = skyState.v[0].rgb, ambUp = skyState.v[1].rgb;
    float mu = dot(dir, sunDir);
    float phase = mix(1.0, 1.0 + 2.2 * pow(max(mu, 0.0), 6.0), 0.5);    // silver lining towards the sun
    float jitter = 0.5; // no temporal accumulation yet: centred samples avoid pixel shimmer/grain
    float T = 1.0;
    vec3 L = vec3(0.0);
    float ext = 0.0045;                                                 // extinction per metre at full density
    for (int i = 0; i < STEPS; i++) {
        float t = t0 + (float(i) + jitter) * dt;
        vec3 p = vec3(ubo.camPos.xy + dir.xy * t + wind, camZ + dir.z * t);
        float d = cloudShape(p, coverage, true);
        if (d < 0.01) continue;
        float tau = 0.0;                                                 // optical depth towards the sun
        for (int k = 1; k <= 3; k++) tau += cloudShape(p + sunDir * (110.0 * float(k)), coverage, false);
        float lit = exp(-tau * 110.0 * ext * 1.2) * clamp(sunDir.z * 6.0, 0.0, 1.0);
        float h = clamp((p.z - CLOUD_BASE) / (CLOUD_TOP - CLOUD_BASE), 0.0, 1.0);
        vec3 amb = ambUp * (0.55 + 0.75 * h);
        vec3 radiance = 0.90 * (sunL * lit * phase * 0.90 + amb * 0.78);
        float a = 1.0 - exp(-d * ext * dt);
        L += T * a * radiance;
        T *= 1.0 - a;
        if (T < 0.02) break;
    }
    float horizonFade = smoothstep(0.02, 0.16, dir.z);
    vec3 haze = skyState.v[3].rgb * ubo.env[9].y;
    float cover = (1.0 - T) * horizonFade;
    return vec4(mix(haze * (1.0 - T), L, horizonFade) * horizonFade, 1.0 - cover);
}

// env[2].w selects the sky implementation: 1 = HDR panoramas, 2 = procedural dynamic sky, 3 = atmosphere LUTs.
vec3 skyRadiance(vec3 dir) {
    if (ubo.env[2].w > 2.5) return atmosphereRadiance(dir);
    if (ubo.env[2].w > 1.5) return proceduralSky(dir);
    const float PI = 3.14159265;
    float az = atan(dir.y, dir.x);
    float v = 0.5 - asin(clamp(dir.z, -1.0, 1.0)) / PI;
    vec3 a = skySample(int(ubo.env[2].x + 0.5), vec2((az + ubo.env[3].x) / (2.0 * PI) + 0.5, v)) * ubo.env[3].z;
    vec3 b = skySample(int(ubo.env[2].y + 0.5), vec2((az + ubo.env[3].y) / (2.0 * PI) + 0.5, v)) * ubo.env[3].w;
    vec3 sky = mix(a, b, ubo.env[2].z);
    float oc = ubo.env[5].x;
    if (oc > 0.001) {
        vec3 o = texture(sky7, vec2(az / (2.0 * PI) + 0.5, v)).rgb * ubo.env[5].y;
        sky = mix(sky, o, oc);
    }
    return sky;
}

layout(set = 0, binding = 5) uniform sampler2D shadowMap0;
layout(set = 0, binding = 6) uniform sampler2D shadowMap1;
layout(set = 0, binding = 7) uniform sampler2D shadowMap2;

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

// returns 1 = fully lit, 0 = fully shadowed
float sunShadow(vec3 wp, vec3 n) {
    if (ubo.shadow[12].w < 0.5) return 1.0;
    float vz = -(ubo.view * vec4(wp, 1.0)).z;
    int c;
    if (vz < ubo.shadow[12].x) c = 0;
    else if (vz < ubo.shadow[12].y) c = 1;
    else if (vz < ubo.shadow[12].z) c = 2;
    else return 1.0;
    float texel = c == 0 ? ubo.shadow[13].x : (c == 1 ? ubo.shadow[13].y : ubo.shadow[13].z);
    vec3 p = wp + n * texel * 1.5; // normal-offset bias
    mat4 m = mat4(ubo.shadow[c * 4], ubo.shadow[c * 4 + 1], ubo.shadow[c * 4 + 2], ubo.shadow[c * 4 + 3]);
    vec4 ls = m * vec4(p, 1.0);
    vec2 uv = ls.xy * 0.5 + 0.5;
    if (any(lessThan(uv, vec2(0.0))) || any(greaterThan(uv, vec2(1.0))) || ls.z > 1.0) return 1.0;
    float ndlS = max(dot(n, normalize(ubo.sunDir.xyz)), 0.0);
    float depth = ls.z - max(0.0006 * (1.0 - ndlS), 0.0002);
    float s = c == 0 ? shadowTaps(shadowMap0, uv, depth)
            : (c == 1 ? shadowTaps(shadowMap1, uv, depth) : shadowTaps(shadowMap2, uv, depth));
    float fade = smoothstep(ubo.shadow[12].z * 0.85, ubo.shadow[12].z, vz);
    return mix(s, 1.0, fade);
}

layout(input_attachment_index = 0, set = 0, binding = 1) uniform subpassInput gAlbedo;
layout(input_attachment_index = 1, set = 0, binding = 2) uniform subpassInput gNormal;
layout(input_attachment_index = 2, set = 0, binding = 3) uniform subpassInput gBaked;
layout(input_attachment_index = 3, set = 0, binding = 4) uniform subpassInput gDepth;

layout(location = 0) out vec4 outColor;

void main() {
    float depth = subpassLoad(gDepth).r;
    vec2 ndcXY = gl_FragCoord.xy / vec2(ubo.fogParams.z, ubo.fogParams.w) * 2.0 - 1.0;
    if (depth >= 1.0) {
        if (ubo.env[2].w < 0.5) discard; // no sky assets: keep the flat clear colour
        vec4 far4 = inverse(ubo.proj * ubo.view) * vec4(ndcXY, 1.0, 1.0);
        vec3 viewDir = normalize(far4.xyz / far4.w - ubo.camPos.xyz);
        vec3 skyCol = skyRadiance(viewDir);
        if (ubo.env[2].w > 2.5) {
            vec4 cl = cumulusClouds(viewDir);
            skyCol = (skyCol + sunDiskRadiance(viewDir) + nightSkyLayer(viewDir)) * cl.a + cl.rgb;
        }
        outColor = vec4(skyCol, 0.0);
        return;
    }

    vec4 wp4 = inverse(ubo.proj * ubo.view) * vec4(ndcXY, depth, 1.0);
    vec3 vWorldPos = wp4.xyz / wp4.w;

    vec3 n = normalize(subpassLoad(gNormal).xyz);
    vec3 base = subpassLoad(gAlbedo).rgb;
    vec4 vColor = subpassLoad(gBaked);
    vec3 l = normalize(ubo.sunDir.xyz);

    // ---- per-fragment weather zone blending ----
    // zones overwrite sun/ambient/fog inside their volume with smooth falloff;
    // overlapping zones are weight-normalized, remaining weight = global default
    float accSunScale = 0.0, accAmbScale = 0.0, wsum = 0.0;
    vec3 accSunTint = vec3(0.0);
    float accFs = 0.0, accFe = 0.0, fogW = 0.0;
    float indoorW = 0.0; // weight of the 96 dungeon/cave zones only (indices >= 96 are authored surface zones)
    vec3 accFog = vec3(0.0);
    for (int i = 0; i < 98; i++) {
        if (i >= 96 && skyIsAtmosphere()) continue; // authored surface zones are superseded by the atmosphere sky (Adanos has no such zones)
        vec4 z0 = ubo.zones[i * 6];
        vec4 z1 = ubo.zones[i * 6 + 1];
        vec3 rel = vWorldPos - z0.xyz;
        float w;
        if (z0.w < 0.5) {
            // sphere: z1.x = inner radius, z1.y = outer radius
            float d = length(rel);
            w = 1.0 - smoothstep(z1.x, z1.y, d);
        } else {
            // box: z1.xyz inner half-extends, z2 outer half-extends (axis-aligned approx)
            vec4 z2 = ubo.zones[i * 6 + 2];
            vec3 t = (abs(rel) - z1.xyz) / max(z2.xyz - z1.xyz, vec3(0.001));
            w = 1.0 - clamp(max(t.x, max(t.y, t.z)), 0.0, 1.0);
        }
        if (w > 0.001) {
            if (i < 96) indoorW += w;
            vec4 z3 = ubo.zones[i * 6 + 3];
            vec4 z4 = ubo.zones[i * 6 + 4];
            accSunTint += z3.rgb * w;
            accSunScale += z3.w * w;
            accAmbScale += z4.x * w;
            if (z4.w > 0.5 && (i < 96 || !adanosFogOn())) { // authored surface zones' fog is superseded by the Adanos fog model
                vec4 z5 = ubo.zones[i * 6 + 5];
                vec3 zoneFog = z5.rgb;
                if (i >= 96) zoneFog *= clamp(ubo.env[7].w, 0.0, 1.0);
                accFog += zoneFog * w;
                accFs += z4.y * w;
                accFe += z4.z * w;
                fogW += w;
            }
            wsum += w;
        }
    }
    float zw = min(wsum, 1.0);
    float sunScale = 1.0, ambScaleZ = 1.0;
    vec3 sunTint = vec3(1.0);
    vec3 fogCol = ubo.fogColor.rgb;
    if (skyIsAtmosphere() && ubo.env[9].z > 0.5) fogCol = atmoFogColor(vWorldPos);
    float fogStart = ubo.fogParams.x, fogEnd = ubo.fogParams.y;
    if (wsum > 0.001) {
        sunTint = mix(vec3(1.0), accSunTint / wsum, zw);
        sunScale = mix(1.0, accSunScale / wsum, zw);
        ambScaleZ = mix(1.0, accAmbScale / wsum, zw);
        if (fogW > 0.001) {
            fogCol = mix(fogCol, accFog / fogW, zw);
            fogStart *= mix(1.0, accFs / fogW, zw);
            fogEnd *= mix(1.0, accFe / fogW, zw);
        }
    }
    vec3 zoneSun = skySunLight(ubo.sunColor.rgb) * sunTint * sunScale;

    // surface weather: wet = darker albedo, snow cover = white on upward faces; neither inside dungeons
    float indoor = clamp(indoorW, 0.0, 1.0);
    float wet = ubo.env[4].z * (1.0 - indoor);
    float snowC = ubo.env[4].w * (1.0 - indoor);
    float upFace = smoothstep(0.35, 0.8, n.z);
    float snowAmt = clamp(snowC * upFace * 1.4, 0.0, 1.0);
    base = mix(base, vec3(0.86, 0.89, 0.94), snowAmt * 0.92);
    base *= mix(1.0, 0.62, wet * (1.0 - snowAmt));

    float ndl = max(dot(n, l), 0.0);
    float hemi = clamp(n.z * 0.5 + 0.5, 0.0, 1.0);
    vec3 skyAmb = skyAmbientHigh(ubo.env[0].rgb);
    vec3 gndAmb = skyAmbientLow(ubo.env[1].rgb);
    vec3 amb = mix(gndAmb, skyAmb, hemi) * 0.95 * ambScaleZ * (skyIsAtmosphere() ? ubo.env[8].w : 1.0);

    // Adanos world.hlsl: vertex diffuse alpha is a shade factor,
    // baked = lerp(.65, 1, shade); diffuse light = ambient*baked + sun*ndl*visibility.
    float shade = clamp(vColor.r, 0.0, 1.0);
    float baked = mix(0.65, 1.0, shade);
    vec3 ambientContribution = base * amb * baked;
    vec3 col = base * (zoneSun * ndl * sunShadow(vWorldPos, n) + localLightDiffuse(vWorldPos, n)) + ambientContribution;

    // wet sheen: Fresnel sky reflection on rain-wet surfaces. It is sky-light reflection,
    // so it belongs to the ambient share used by the GI/AO composite.
    vec3 ambientReflection = vec3(0.0);
    if (wet > 0.01) {
        vec3 V = normalize(ubo.camPos.xyz - vWorldPos);
        float fres = min(0.04 + 0.96 * pow(1.0 - max(dot(n, V), 0.0), 5.0), 0.3);
        vec3 refl = min(skyRadiance(reflect(-V, n)), vec3(3.0));
        ambientReflection = refl * fres * wet * (1.0 - snowAmt) * (0.15 + 0.35 * upFace);
        col += ambientReflection;
    }

    float dist = length(vWorldPos - ubo.camPos.xyz);
    float f = clamp((dist - fogStart) / max(fogEnd - fogStart, 1.0), 0.0, 1.0);
    float fogAmount = clamp(f * f * 0.6 + f * 0.4, 0.0, 1.0);
    if (adanosFogOn()) fogAmount = clamp(mix(adanosFogAmount(vWorldPos), fogAmount, fogW > 0.001 ? zw : 0.0), 0.0, 1.0);
    vec3 ambientAfterFog = (ambientContribution + ambientReflection) * (1.0 - fogAmount);
    col = mix(col, fogCol, fogAmount);
    const vec3 luma = vec3(0.2126, 0.7152, 0.0722);
    float ambientShare = clamp(dot(ambientAfterFog, luma) / max(dot(col, luma), 1e-4), 0.0, 1.0);
    outColor = vec4(col, ambientShare);
}
