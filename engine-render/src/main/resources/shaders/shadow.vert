#version 450

// Depth-only cascade pass: instance matrix * light view-projection (push constant).
layout(location = 0) in vec3 inPos;
layout(location = 2) in vec2 inUV;
layout(location = 3) in vec4 inInst0;
layout(location = 4) in vec4 inInst1;
layout(location = 5) in vec4 inInst2;
layout(location = 6) in vec4 inInst3;
layout(location = 7) in vec4 inColor;

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 sunDir;
    vec4 sunColor;
    vec4 camPos;
    vec4 fogColor;
    vec4 fogParams;
} ubo;

layout(push_constant) uniform PC {
    mat4 lightVP;
    float alphaRef;
    float graphMode;
} pc;

layout(location = 0) out vec2 vUV;
layout(location = 1) flat out float vGrassFade;

void main() {
    mat4 im = mat4(inInst0, inInst1, inInst2, inInst3);
    vec3 localPos = inPos;
    int graphMode = int(pc.graphMode + 0.5);
    // Painted grass uses those bottom-row slots for its instance tint in the color
    // pass. They are metadata, not part of the affine transform.
    im[0].w = 0.0;
    im[1].w = 0.0;
    im[2].w = 0.0;
    vGrassFade = (graphMode & 32) != 0
        ? 1.0 - smoothstep(50.0, 150.0, distance(im[3].xyz, ubo.camPos.xyz))
        : 1.0;
    if ((graphMode & 128) != 0) {
        // Legacy tree cards: the shadow silhouette has to use the same camera-plane
        // card geometry as the colour pass, not the unrotated source quad.
        vec3 center = inColor.yzw;
        vec2 cardOffset = (inPos - center).xy;
        vec3 centerWorld = (im * vec4(center, 1.0)).xyz;
        float scale = (length(im[0].xyz) + length(im[1].xyz) + length(im[2].xyz)) / 3.0;
        vec3 right = normalize(vec3(ubo.view[0].x, ubo.view[1].x, ubo.view[2].x));
        vec3 up = normalize(vec3(ubo.view[0].y, ubo.view[1].y, ubo.view[2].y));
        vec3 radial = right * cardOffset.x * scale + up * cardOffset.y * scale;
        gl_Position = pc.lightVP * vec4(centerWorld + radial, 1.0);
    } else {
        if ((graphMode & 64) != 0) {
            // Exact SpeedTree leaves: camera forward in tree-local space, then the
            // same shared yaw/pitch card basis as world.vert. Adanos' ShadowVS runs
            // the ordinary world vertex path, so leaf silhouettes use this geometry too.
            vec3 center = inColor.yzw;
            vec3 sourceOffset = inPos - center;
            vec3 cameraForward = -normalize(vec3(ubo.view[0].z, ubo.view[1].z, ubo.view[2].z));
            vec3 local = normalize(inverse(mat3(im)) * cameraForward);
            float yaw = -atan(local.z, local.x);
            float pitch = asin(clamp(local.y, -1.0, 1.0));
            float cy = cos(yaw), sy = sin(yaw), cp = cos(pitch), sp = sin(pitch);
            vec3 axisX = vec3(cy * cp, sp, -sy * cp);
            vec3 axisY = vec3(-cy * sp, cp, sy * sp);
            vec3 axisZ = vec3(sy, 0.0, cy);
            localPos = center + axisX * sourceOffset.x + axisY * sourceOffset.y + axisZ * sourceOffset.z;
        }
        gl_Position = pc.lightVP * (im * vec4(localPos, 1.0));
    }
    // Same xcmsh pre-flip round trip as the color pass; vegetation keeps authored V.
    vUV = vec2(inUV.x, (graphMode & 32) != 0 ? inUV.y : 1.0 - inUV.y);
}
