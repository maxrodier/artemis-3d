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
    float materialIndex;
    float grassFadeDistance;
} pc;

layout(location = 0) out vec2 vUV;
layout(location = 1) flat out float vGrassFade;

void main() {
    mat4 im = mat4(inInst0, inInst1, inInst2, inInst3);
    vec3 localPos = inPos;
    int graphMode = int(pc.graphMode + 0.5);
    float grassFadeDistance = max(pc.grassFadeDistance, 0.001);
    vGrassFade = (graphMode & 32) != 0
        ? 1.0 - smoothstep(grassFadeDistance / 3.0, grassFadeDistance, distance(im[3].xyz, ubo.camPos.xyz))
        : 1.0;
    // Leaf and tree cards face the camera in the colour pass. Here they face the light instead: a camera-facing
    // card can turn edge-on to the sun and lose its shadow, and shadows would change as the view turns.
    // Each card is also pushed away from the light by its radius (which leaves the silhouette unchanged), so that
    // it does not shade the visible camera-facing card of the same leaf.
    // The direction comes from the shadow matrix, which may lag the visible sun (artemis.shadowSunStep).
    vec3 lightForward = normalize(vec3(pc.lightVP[0].z, pc.lightVP[1].z, pc.lightVP[2].z));
    if ((graphMode & 128) != 0) {
        // Legacy tree cards: same card geometry as the colour pass, seen from the light.
        vec3 center = inColor.yzw;
        vec2 cardOffset = (inPos - center).xy;
        vec3 centerWorld = (im * vec4(center, 1.0)).xyz;
        float scale = (length(im[0].xyz) + length(im[1].xyz) + length(im[2].xyz)) / 3.0;
        vec3 right = normalize(cross(lightForward, vec3(0.0, 0.0, 1.0)));
        vec3 up = cross(right, lightForward);
        vec3 radial = right * cardOffset.x * scale + up * cardOffset.y * scale;
        gl_Position = pc.lightVP * vec4(centerWorld + radial + lightForward * length(cardOffset) * scale, 1.0);
    } else {
        float cardRadius = 0.0;
        if ((graphMode & 64) != 0) {
            // Exact SpeedTree leaves: light direction in tree-local space, then the
            // same yaw/pitch card basis as world.vert uses for the camera direction.
            vec3 center = inColor.yzw;
            vec3 sourceOffset = inPos - center;
            vec3 local = normalize(inverse(mat3(im)) * lightForward);
            float yaw = -atan(local.z, local.x);
            float pitch = asin(clamp(local.y, -1.0, 1.0));
            float cy = cos(yaw), sy = sin(yaw), cp = cos(pitch), sp = sin(pitch);
            vec3 axisX = vec3(cy * cp, sp, -sy * cp);
            vec3 axisY = vec3(-cy * sp, cp, sy * sp);
            vec3 axisZ = vec3(sy, 0.0, cy);
            localPos = center + axisX * sourceOffset.x + axisY * sourceOffset.y + axisZ * sourceOffset.z;
            cardRadius = length(sourceOffset) * length(im[0].xyz);
        }
        gl_Position = pc.lightVP * (im * vec4(localPos, 1.0) + vec4(lightForward * cardRadius, 0.0));
    }
    // Same xcmsh pre-flip round trip as the color pass; vegetation keeps authored V.
    vUV = vec2(inUV.x, (graphMode & 32) != 0 ? inUV.y : 1.0 - inUV.y);
}
