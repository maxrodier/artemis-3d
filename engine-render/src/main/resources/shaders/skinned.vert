#version 450

// Skinned variant of world.vert: vertex positions/normals are first transformed by the
// bone palette (linear blend skinning in mesh-local space), then by the instance matrix
// exactly like static geometry. Bone data: 8 u8 indices + 8 normalized u8 weights.

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 sunDir;
    vec4 sunColor;
    vec4 camPos;
    vec4 fogColor;
    vec4 fogParams;
} ubo;

layout(set = 1, binding = 0) readonly buffer BonePalette {
    mat4 bones[];
} palette;

layout(location = 0) in vec3 inPos;
layout(location = 1) in vec3 inNorm;
layout(location = 2) in vec2 inUV;
layout(location = 3) in vec4 inInst0;
layout(location = 4) in vec4 inInst1;
layout(location = 5) in vec4 inInst2;
layout(location = 6) in vec4 inInst3;
layout(location = 7) in vec4 inColor;
layout(location = 8) in uvec4 inBones0;
layout(location = 9) in uvec4 inBones1;
layout(location = 10) in vec4 inWeights0;
layout(location = 11) in vec4 inWeights1;

layout(push_constant) uniform PushConstants {
    float uTime;
    float uWater;
    float uAlphaTest;
    float uAlphaMode;
} pc;

layout(location = 0) out vec3 vWorldPos;
layout(location = 1) out vec3 vWorldNorm;
layout(location = 2) out vec2 vUV;
layout(location = 3) out vec4 vColor;
layout(location = 4) flat out float vGrassFade;
layout(location = 5) flat out float vFade;
layout(location = 6) flat out vec3 vInstanceTint;
layout(location = 7) flat out vec3 vBackdropClip;

void main() {
    vBackdropClip = vec3(0.0);
    mat4 im = mat4(inInst0, inInst1, inInst2, inInst3);

    mat4 skin =
        inWeights0[0] * palette.bones[inBones0[0]] +
        inWeights0[1] * palette.bones[inBones0[1]] +
        inWeights0[2] * palette.bones[inBones0[2]] +
        inWeights0[3] * palette.bones[inBones0[3]] +
        inWeights1[0] * palette.bones[inBones1[0]] +
        inWeights1[1] * palette.bones[inBones1[1]] +
        inWeights1[2] * palette.bones[inBones1[2]] +
        inWeights1[3] * palette.bones[inBones1[3]];

    vec4 lp = skin * vec4(inPos, 1.0);
    vec3 ln = mat3(skin) * inNorm;

    vec4 wp = im * vec4(lp.xyz, 1.0);
    vWorldPos = wp.xyz;
    vWorldNorm = mat3(im) * ln;
    vUV = inUV; // xact UVs are already top-down (no OBJ roundtrip)
    vColor = vec4(0.0, 0.0, 0.0, 1.0); // dynamic character: no baked static light, full AO
    vGrassFade = 1.0;
    vFade = 0.0;
    vInstanceTint = vec3(1.0);
    gl_Position = ubo.proj * ubo.view * wp;
}
