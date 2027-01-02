#version 450

// Deferred G-buffer fill for opaque + alpha-tested geometry (subpass 0).
// Lighting is resolved later by light.frag; water and blended materials stay forward.

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 sunDir;
    vec4 sunColor;
    vec4 camPos;
    vec4 fogColor;
    vec4 fogParams;
} ubo;

layout(set = 0, binding = 1) uniform sampler2D tex[4096];
layout(set = 0, binding = 2) uniform sampler2D texDetailA[4096];
layout(set = 0, binding = 3) uniform sampler2D texB[4096];
layout(set = 0, binding = 4) uniform sampler2D texDetailB[4096];
layout(set = 0, binding = 11) uniform sampler2D backdropCoverage;

layout(push_constant) uniform PushConstants {
    float uTime;
    float uWater;   // 0 mesh, 1 water, 2 octahedral impostor
    float uAlphaTest;
    float uAlphaMode;
    vec4 uUvScales; // colorA, detailA, colorB, detailB coordinate scales
    float uGraphMode; // bit0 vertex-alpha blend, bit1 detailA, bit2 detailB
    float uMaterialIndex;
} pc;

layout(location = 0) in vec3 vWorldPos;
layout(location = 1) in vec3 vWorldNorm;
layout(location = 2) in vec2 vUV;
layout(location = 3) in vec4 vColor;
layout(location = 4) flat in float vGrassFade;
layout(location = 5) flat in float vFade;
layout(location = 6) flat in vec3 vInstanceTint;
layout(location = 7) flat in vec3 vBackdropClip;

layout(location = 0) out vec4 outAlbedo;  // rgb albedo
layout(location = 1) out vec4 outNormal;  // world normal xyz
layout(location = 2) out vec4 outBaked;   // rgb G3 baked light, a = vertex AO

void main() {
    int graphMode = int(pc.uGraphMode + 0.5);
    int materialIndex = int(pc.uMaterialIndex + 0.5);
    if ((graphMode & 512) != 0) {
        float handoffDistance = max(ubo.fogParams.y, 1.0);
        bool covered;
        if ((graphMode & 2048) != 0) {
            // Low-poly proxy objects still use the broad resident-detail square:
            // unlike terrain cells, individual props do not provide exact footprint coverage.
            float clipHalfExtent = vBackdropClip.z + 0.05;
            covered = abs(vWorldPos.x - vBackdropClip.x) <= clipHalfExtent
                && abs(vWorldPos.y - vBackdropClip.y) <= clipHalfExtent;
        } else {
            // Low-poly terrain is suppressed only in 100 m sectors that actually
            // contributed a resident high-detail landscape cell. The binary mask is
            // indexed by global world cell, with cell 0 centred in texel 64.
            vec2 cell = floor(vWorldPos.xy / 100.0);
            vec2 coverageUv = (cell + vec2(64.5)) / 128.0;
            covered = all(greaterThanEqual(coverageUv, vec2(0.0)))
                && all(lessThan(coverageUv, vec2(1.0)))
                && textureLod(backdropCoverage, coverageUv, 0.0).r > 0.5;
        }
        if (covered && length(vWorldPos - ubo.camPos.xyz) <= handoffDistance) discard;
    }
    vec3 n = normalize(vWorldNorm);
    // Gothic's vertex normals are authored surface normals. The original meshes use
    // the opposite winding convention from this Vulkan pipeline, so gl_FrontFacing is
    // not a reliable indicator of the visible surface orientation after mirroring.
    // Adanos world.hlsl lights painted vegetation mostly like the ground it
    // grows from; thin two-sided cards otherwise go black on their unlit side.
    if ((graphMode & 32) != 0) n = normalize(mix(n, vec3(0.0, 0.0, 1.0), 0.75));

    vec4 texel;
    bool impostor = pc.uWater > 1.5;
    if (impostor) {
        if (pc.uWater > 2.5) {
        // tree impostor card: blend the two adjacent baked horizontal views (premultiplied alpha)
        float vi = vColor.x;
        float f0 = floor(vi);
        float ft = vi - f0;
        float f1 = mod(f0 + 1.0, 8.0);
        float cu = clamp(vUV.x, 0.004, 0.996);
        vec4 ca = texture(tex[materialIndex], vec2((f0 + cu) / 8.0, vUV.y));
        vec4 cb = texture(tex[materialIndex], vec2((f1 + cu) / 8.0, vUV.y));
        float al = mix(ca.a, cb.a, ft);
        texel = vec4((ca.rgb * ca.a * (1.0 - ft) + cb.rgb * cb.a * ft) / max(al, 1e-4), al);
        } else {
        vec3 dl = normalize(vColor.xyz);
        vec3 abc = vec3(dl.x, dl.z, dl.y);
        vec2 p = abc.xy / (abs(abc.x) + abs(abc.y) + abs(abc.z));
        if (abc.z < 0.0) p = (1.0 - abs(p.yx)) * vec2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
        vec2 f = floor((p * 0.5 + 0.5) * 7.0 + 0.5);
        texel = texture(tex[materialIndex], (f + vUV) / 8.0);
        }
    } else {
        vec4 colorA = texture(tex[materialIndex], vUV * pc.uUvScales.x);
        if ((graphMode & 2) != 0) colorA *= texture(texDetailA[materialIndex], vUV * pc.uUvScales.y);
        if ((graphMode & 1) != 0) {
            vec4 colorB = texture(texB[materialIndex], vUV * pc.uUvScales.z);
            if ((graphMode & 4) != 0) colorB *= texture(texDetailB[materialIndex], vUV * pc.uUvScales.w);
            texel = mix(colorA, colorB, clamp(vColor.r, 0.0, 1.0));
        } else {
            texel = colorA;
        }
    }
    if ((graphMode & 4096) != 0) {
        // tree foliage: mip averaging pulls alpha under the cutoff, so compensate per mip level.
        // Impostor cards sample one of 8 atlas columns, hence the U scale.
        vec2 uv = impostor ? vec2(vUV.x / 8.0, vUV.y) : vUV * pc.uUvScales.x;
        texel.a *= 1.0 + max(textureQueryLod(tex[materialIndex], uv).x, 0.0) * 0.25;
    }
    if ((graphMode & 32) != 0) texel.rgb *= vInstanceTint;
    if ((graphMode & 32) != 0) {
        // Adanos dissolves grass with the same 4x4 ordered clip used for LOD
        // fades. The vertex stage supplies one fade value for the whole plant.
        float grassVisibility = vGrassFade;
        if (grassVisibility <= 0.0) discard;
        ivec2 bp = ivec2(gl_FragCoord.xy) & 3;
        int bayerIndex = bp.y * 4 + bp.x;
        int bayer[16] = int[16](0,8,2,10,12,4,14,6,3,11,1,9,15,7,13,5);
        float threshold = (float(bayer[bayerIndex]) + 0.5) / 16.0;
        if (threshold >= grassVisibility) discard;
    }
    if (vFade != 0.0) {
        // Adanos LOD crossfade: screen-door 4x4 Bayer, incoming keeps threshold < progress,
        // outgoing keeps the complementary pixels.
        float fp = abs(vFade) - 1.0;
        ivec2 fbp = ivec2(gl_FragCoord.xy) & 3;
        int fbayer[16] = int[16](0,8,2,10,12,4,14,6,3,11,1,9,15,7,13,5);
        float fthr = (float(fbayer[fbp.y * 4 + fbp.x]) + 0.5) / 16.0;
        if (vFade > 0.0 ? fthr >= fp : fthr < fp) discard;
    }
    if (pc.uAlphaTest > 0.0 && texel.a <= pc.uAlphaTest) discard;

    outAlbedo = vec4(texel.rgb, 1.0);
    // Alpha-tested foliage/cards are thin translucent occluders rather than solid
    // walls. Keep that classification in the unused normal alpha channel for the
    // screen-space GI pass; the lighting subpass only reads xyz.
    float thinTranslucent = (impostor || pc.uAlphaTest > 0.0 || (graphMode & 32) != 0) ? 1.0 : 0.0;
    outNormal = vec4(n, thinTranslucent);
    outBaked = impostor ? vec4(0.0, 0.0, 0.0, 1.0) : vColor;
}
