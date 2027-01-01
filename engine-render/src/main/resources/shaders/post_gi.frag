#version 450

// Half-resolution screen-space ambient occlusion and one-bounce indirect-light estimate.
// The scene alpha channel carries the lighting resolve's ambient share. This pass only
// estimates visibility/bounce; post_gi_apply.frag decides how much of the pixel is scaled.

layout(location = 0) in vec2 fragTexCoord;

layout(set = 0, binding = 0) uniform sampler2D sceneTex;
layout(set = 0, binding = 1) uniform sampler2D giTex; // unused here; keeps one shared descriptor layout
layout(set = 0, binding = 2) uniform sampler2D depthTex;
layout(set = 0, binding = 3) uniform sampler2D normalTex;
layout(set = 0, binding = 4) uniform sampler2D albedoTex;
layout(set = 0, binding = 5) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 sunDir;
    vec4 sunColor;
    vec4 camPos;
    vec4 fogColor;
    vec4 fogParams;
} ubo;

layout(set = 0, binding = 6) uniform SkyStateUBO {
    vec4 v[8]; // 0 direct, 1 ambient up, 2 ambient down, matching skystate.glsl
} skyState;

layout(push_constant) uniform GiPushConstants {
    float radius;
    float giStrength;
    float aoStrength;
    float enabled;
} pc;

layout(location = 0) out vec4 outColour;

const int SAMPLE_COUNT = 20;
const float PI = 3.14159265359;

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec2 hash22(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.xx + p3.yz) * p3.zy);
}

// Reconstruct view position using the engine's standard perspective projection.
// View space looks down -Z, so visible depths are negative z values.
vec3 viewPosition(vec2 uv, float depth) {
    vec2 ndc = uv * 2.0 - 1.0;
    float vz = -ubo.proj[3][2] / (depth + ubo.proj[2][2]);
    return vec3(ndc.x * (-vz) / ubo.proj[0][0],
                ndc.y * (-vz) / ubo.proj[1][1],
                vz);
}

vec2 projectUv(vec3 viewPos) {
    vec4 clip = ubo.proj * vec4(viewPos, 1.0);
    vec2 ndc = clip.xy / max(clip.w, 1e-6);
    return ndc * 0.5 + 0.5;
}

vec3 cosineHemisphere(vec3 n, vec2 rnd) {
    float phi = 2.0 * PI * rnd.y;
    float sinTheta = sqrt(clamp(rnd.x, 0.0, 1.0));
    vec3 up = abs(n.z) < 0.92 ? vec3(0.0, 0.0, 1.0) : vec3(0.0, 1.0, 0.0);
    vec3 tangent = normalize(cross(up, n));
    vec3 bitangent = cross(n, tangent);
    return normalize(tangent * (sinTheta * cos(phi))
        + bitangent * (sinTheta * sin(phi))
        + n * sqrt(max(0.0, 1.0 - rnd.x)));
}

void main() {
    outColour = vec4(0.0);
    if (pc.enabled < 0.5) return;

    float depth = texture(depthTex, fragTexCoord).r;
    if (depth >= 0.999999) return;

    vec4 normalWorldEncoded = texture(normalTex, fragTexCoord);
    vec3 normalWorld = normalWorldEncoded.xyz;
    if (dot(normalWorld, normalWorld) < 1e-6) return;
    normalWorld = normalize(normalWorld);
    float receiverThin = clamp(normalWorldEncoded.a, 0.0, 1.0);
    vec3 centerView = viewPosition(fragTexCoord, depth);
    float centerDistance = max(-centerView.z, 0.1);
    mat3 viewToWorld = transpose(mat3(ubo.view));

    // Gather visible neighbouring surfaces in a screen disk whose size corresponds to
    // pc.radius metres at this depth. Unlike endpoint-only random hemisphere sampling,
    // every non-sky tap is a real visible surface; the geometric weight then decides
    // whether it lies above the receiving tangent plane. This is a compact first-pass
    // HBAO/SSGI approximation and is intentionally conservative near flat surfaces.
    vec2 projectionScale = vec2(ubo.proj[0][0], abs(ubo.proj[1][1]));
    vec2 radiusUv = projectionScale * pc.radius / (2.0 * centerDistance);
    radiusUv = min(radiusUv, vec2(0.04));

    vec2 pixel = gl_FragCoord.xy;
    float rotation = hash12(pixel + vec2(11.7, 31.3)) * 2.0 * PI;
    float jitter = hash12(pixel + vec2(47.1, 5.9));

    float occlusion = 0.0;
    vec3 bounce = vec3(0.0);
    for (int i = 0; i < SAMPLE_COUNT; i++) {
        float spiral = (float(i) + jitter) / float(SAMPLE_COUNT);
        float angle = rotation + float(i) * 2.39996323; // golden-angle spiral
        vec2 sampleUv = fragTexCoord + vec2(cos(angle), sin(angle)) * (sqrt(spiral) * radiusUv);
        if (sampleUv.x < 0.0 || sampleUv.x > 1.0 || sampleUv.y < 0.0 || sampleUv.y > 1.0) continue;
        float sampleDepth = texture(depthTex, sampleUv).r;
        if (sampleDepth >= 0.999999) continue;

        vec3 hitView = viewPosition(sampleUv, sampleDepth);
        vec3 deltaView = hitView - centerView;
        float surfaceDistance = length(deltaView);
        if (surfaceDistance < 1e-3 || surfaceDistance > pc.radius * 1.35) continue;

        vec3 deltaWorld = viewToWorld * deltaView;
        vec3 dirWorld = deltaWorld / surfaceDistance;
        float elevation = dot(dirWorld, normalWorld);
        float range = 1.0 - smoothstep(pc.radius * 0.45, pc.radius * 1.15, surfaceDistance);
        if (range <= 0.0) continue;

        // Tangent-plane bias: coplanar depth noise should not count as occlusion.
        // Thin alpha-tested foliage is different: light wraps and transmits through
        // leaves, so it still contributes color bleed at grazing or back-facing angles.
        // Its occlusion is correspondingly reduced; treating leaf cards as solid walls
        // otherwise turns whole canopies into flat black blobs.
        float abovePlane = max(elevation - 0.07, 0.0) / 0.93;
        occlusion += abovePlane * range * mix(1.0, 0.55, receiverThin);

        float hitThin = clamp(texture(normalTex, sampleUv).a, 0.0, 1.0);
        float thin = max(receiverThin, hitThin);
        float bounceOrientation = max(abovePlane, thin * (0.25 + 0.75 * abs(elevation)));
        float attenuation = 1.0 / (1.0 + 0.16 * surfaceDistance * surfaceDistance);
        float weight = bounceOrientation * range * attenuation;
        if (weight > 0.0) {
            bounce += max(texture(sceneTex, sampleUv).rgb, vec3(0.0)) * weight;
        }
    }

    float ao = clamp(1.0 - (occlusion / float(SAMPLE_COUNT)) * pc.aoStrength * 2.0, 0.0, 1.0);

    // Adanos treats GI as a ratio against what the open sky would send. Surface
    // albedo cancels out of that ratio: the gather estimates incident surface light,
    // while the apply pass multiplies the ratio by this pixel's open-sky light and
    // albedo. This keeps the effect meaningful on dark soil without making pale rock
    // glow, and makes giStrength a ratio control rather than an exposure-dependent gain.
    float hemi = clamp(normalWorld.z / 3.0 + 0.5, 0.0, 1.0);
    vec3 openSkyLight = max(mix(skyState.v[2].rgb, skyState.v[1].rgb, hemi) * 0.95, vec3(1e-4));
    vec3 surfaceLight = bounce * (pc.giStrength / float(SAMPLE_COUNT));
    vec3 bounceRatio = surfaceLight / openSkyLight;
    outColour = vec4(min(bounceRatio, vec3(8.0)), ao);
}
