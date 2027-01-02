#version 450

// Applies the filtered half-resolution GI/AO estimate to the lit HDR scene.
// sceneTex alpha is the ambient share written by light.frag. AO scales mostly that
// share (plus a small direct-light micro-shadowing fraction); bounce is strongest on
// ambient-dominated pixels but is not completely removed from sunlit surfaces.

layout(location = 0) in vec2 fragTexCoord;

layout(set = 0, binding = 0) uniform sampler2D sceneTex;
layout(set = 0, binding = 1) uniform sampler2D giTex;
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

layout(push_constant) uniform ApplyPushConstants {
    float directAoShare;
    float directGiShare;
    float enabled;
    float debug;
} pc;

layout(location = 0) out vec4 outColour;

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

float viewDistance(vec2 uv, float depth) {
    if (depth <= 0.0) return 1e6;
    return -viewPosition(uv, depth).z;
}

vec4 upsampleGi(vec2 uv, float centerDistance, vec3 centerNormal) {
    vec2 halfSize = vec2(textureSize(giTex, 0));
    vec2 pos = uv * halfSize - 0.5;
    vec2 base = floor(pos);
    vec2 f = pos - base;
    vec4 sum = vec4(0.0);
    float weightSum = 0.0;
    for (int y = 0; y < 2; y++) {
        for (int x = 0; x < 2; x++) {
            vec2 texel = base + vec2(float(x), float(y));
            vec2 sampleUv = (texel + 0.5) / halfSize;
            if (sampleUv.x < 0.0 || sampleUv.x > 1.0 || sampleUv.y < 0.0 || sampleUv.y > 1.0) continue;
            float bilinear = (x == 0 ? 1.0 - f.x : f.x) * (y == 0 ? 1.0 - f.y : f.y);
            float sampleDepth = texture(depthTex, sampleUv).r;
            float sampleDistance = viewDistance(sampleUv, sampleDepth);
            vec3 sampleNormal = texture(normalTex, sampleUv).xyz;
            float normalWeight = 1.0;
            if (dot(sampleNormal, sampleNormal) > 1e-6) {
                normalWeight = pow(max(dot(normalize(sampleNormal), centerNormal), 0.0), 4.0);
            }
            float depthWeight = exp(-abs(sampleDistance - centerDistance) / max(centerDistance * 0.04, 0.35));
            float w = (bilinear + 0.02) * depthWeight * normalWeight;
            sum += texture(giTex, sampleUv) * w;
            weightSum += w;
        }
    }
    if (weightSum > 1e-5) return sum / weightSum;
    return texture(giTex, uv);
}

void main() {
    vec4 scene = texture(sceneTex, fragTexCoord);
    if (pc.enabled < 0.5) {
        outColour = scene;
        return;
    }
    float depth = texture(depthTex, fragTexCoord).r;
    if (depth <= 0.0) {
        outColour = scene;
        return;
    }
    vec3 normal = texture(normalTex, fragTexCoord).xyz;
    if (dot(normal, normal) < 1e-6) {
        outColour = scene;
        return;
    }
    normal = normalize(normal);
    float centerDistance = viewDistance(fragTexCoord, depth);
    vec4 gi = upsampleGi(fragTexCoord, centerDistance, normal);

    float ambientShare = clamp(scene.a, 0.0, 1.0);
    if (pc.debug > 4.5) {
        // Exact reversed-Z depth probe used for culling/rasterization identity comparisons.
        // Identical input depths quantize identically in the HDR capture; differing depths
        // almost always remain distinguishable in at least the red channel.
        outColour = vec4(depth, depth, depth, 1.0);
        return;
    }
    if (pc.debug > 3.5) {
        vec3 reconstructed = viewPosition(fragTexCoord, depth);
        vec2 roundtrip = projectUv(reconstructed);
        float err = length(roundtrip - fragTexCoord) * 100.0;
        outColour = vec4(clamp(err, 0.0, 1.0), clamp(centerDistance / 100.0, 0.0, 1.0), 0.0, 1.0);
        return;
    }
    if (pc.debug > 2.5) {
        outColour = vec4(vec3(ambientShare), 1.0);
        return;
    }
    if (pc.debug > 1.5) {
        outColour = vec4(max(gi.rgb, vec3(0.0)), 1.0);
        return;
    }
    if (pc.debug > 0.5) {
        outColour = vec4(vec3(clamp(gi.a, 0.0, 1.0)), 1.0);
        return;
    }
    // Adanos-style ratio composite. gi.a is the sky-visibility/occlusion ratio;
    // gi.rgb is additional surface light as a ratio of open-sky light. Their sum is
    // the total indirect-light ratio. Up to 1 it scales the pixel's ambient share;
    // beyond 1 it is added as light on the surface colour. Direct light receives
    // only a small micro-shadowing share of the occlusion. This avoids the exposure-
    // dependent absolute-unit addition used by the first experimental pass.
    float ao = clamp(gi.a, 0.0, 1.0);
    vec3 lightRatio = vec3(ao) + max(gi.rgb, vec3(0.0));

    float hemi = clamp(normal.z / 3.0 + 0.5, 0.0, 1.0);
    vec3 openSkyLight = max(mix(skyState.v[2].rgb, skyState.v[1].rgb, hemi) * 0.95, vec3(1e-4));
    vec3 albedo = max(texture(albedoTex, fragTexCoord).rgb, vec3(0.0));
    vec3 openSkySurface = openSkyLight * albedo;

    float directShare = 1.0 - ambientShare;
    vec3 factor = vec3(directShare) + ambientShare * min(lightRatio, vec3(1.0));
    factor -= directShare * pc.directAoShare * (1.0 - ao);
    vec3 color = scene.rgb * max(factor, vec3(0.0));
    // The exact oracle composite adds all light beyond open sky. This first-pass
    // screen-space gather is less reliable on directly lit surfaces (moving leaves,
    // missing thickness and no temporal history), so keep its conservative direct-
    // surface share control instead of letting noisy sunlit textures halo.
    float bounceShare = mix(pc.directGiShare, 1.0, ambientShare);
    color += openSkySurface * max(lightRatio - vec3(1.0), vec3(0.0)) * bounceShare;
    outColour = vec4(max(color, vec3(0.0)), scene.a);
}
