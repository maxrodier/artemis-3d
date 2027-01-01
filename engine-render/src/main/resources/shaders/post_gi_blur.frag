#version 450

// Depth/normal-aware separable blur for the half-resolution GI/AO estimate.

layout(location = 0) in vec2 fragTexCoord;

layout(set = 0, binding = 0) uniform sampler2D giTex;
layout(set = 0, binding = 1) uniform sampler2D giTexUnused;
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

layout(push_constant) uniform BlurPushConstants {
    vec2 direction;
    float unused0;
    float unused1;
} pc;

layout(location = 0) out vec4 outColour;

vec3 viewPosition(vec2 uv, float depth) {
    vec2 ndc = uv * 2.0 - 1.0;
    float vz = -ubo.proj[3][2] / (depth + ubo.proj[2][2]);
    return vec3(ndc.x * (-vz) / ubo.proj[0][0],
                ndc.y * (-vz) / ubo.proj[1][1],
                vz);
}

float viewDistance(vec2 uv) {
    float depth = texture(depthTex, uv).r;
    if (depth >= 0.999999) return 1e6;
    return -viewPosition(uv, depth).z;
}

void main() {
    float centerDepth = texture(depthTex, fragTexCoord).r;
    if (centerDepth >= 0.999999) {
        outColour = vec4(0.0, 0.0, 0.0, 1.0);
        return;
    }
    float centerDistance = -viewPosition(fragTexCoord, centerDepth).z;
    vec3 centerNormal = normalize(texture(normalTex, fragTexCoord).xyz);

    // GI is low-frequency and can be filtered wider than occlusion. Keep the
    // alpha/AO channel on the stricter edge-aware weights so contact shading
    // does not leak across silhouettes, while RGB bounce gets a broader kernel
    // that suppresses Monte-Carlo blotching.
    const float spatial[7] = float[](0.22, 0.20, 0.15, 0.09, 0.04, 0.015, 0.005);
    vec4 centerGi = texture(giTex, fragTexCoord);
    vec3 giSum = centerGi.rgb * spatial[0];
    float aoSum = centerGi.a * spatial[0];
    float giWeightSum = spatial[0];
    float aoWeightSum = spatial[0];
    for (int i = 1; i < 7; i++) {
        for (int side = 0; side < 2; side++) {
            vec2 uv = fragTexCoord + pc.direction * float(i) * (side == 0 ? 1.0 : -1.0);
            if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) continue;
            float d = viewDistance(uv);
            vec3 n = texture(normalTex, uv).xyz;
            float nlen = dot(n, n);
            if (nlen < 1e-6) continue;
            n = normalize(n);
            float depthDelta = abs(d - centerDistance);
            float aoDepthWeight = exp(-depthDelta / max(centerDistance * 0.035, 0.25));
            float aoNormalWeight = pow(max(dot(n, centerNormal), 0.0), 8.0);
            float giDepthWeight = exp(-depthDelta / max(centerDistance * 0.10, 0.75));
            float giNormalWeight = pow(max(dot(n, centerNormal), 0.0), 2.0);
            // Occlusion carries visible contact structure; confine it to the inner
            // taps. Only the color-bounce convolution uses the full wide kernel.
            float aoSpatial = i <= 3 ? spatial[i] : 0.0;
            float aoW = aoSpatial * aoDepthWeight * aoNormalWeight;
            float giW = spatial[i] * giDepthWeight * giNormalWeight;
            vec4 gi = texture(giTex, uv);
            giSum += gi.rgb * giW;
            aoSum += gi.a * aoW;
            giWeightSum += giW;
            aoWeightSum += aoW;
        }
    }
    outColour = vec4(giSum / max(giWeightSum, 1e-5), aoSum / max(aoWeightSum, 1e-5));
}
