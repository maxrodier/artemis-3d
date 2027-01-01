#version 450

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 sunDir;
    vec4 sunColor;
    vec4 camPos;
    vec4 fogColor;
    vec4 fogParams;
} ubo;

layout(location = 0) in vec3 inPos;
layout(location = 1) in vec3 inNorm;
layout(location = 2) in vec2 inUV;
layout(location = 3) in vec4 inInst0;
layout(location = 4) in vec4 inInst1;
layout(location = 5) in vec4 inInst2;
layout(location = 6) in vec4 inInst3;
layout(location = 7) in vec4 inColor;

layout(push_constant) uniform PushConstants {
    float uTime;
    float uWater;
    float uAlphaTest;
    float uAlphaMode;
    vec4 uUvScales;
    float uGraphMode;
    float uMaterialIndex;
} pc;

layout(location = 0) out vec3 vWorldPos;
layout(location = 1) out vec3 vWorldNorm;
layout(location = 2) out vec2 vUV;
layout(location = 3) out vec4 vColor;
layout(location = 4) flat out float vGrassFade;
layout(location = 5) flat out float vFade;
layout(location = 6) flat out vec3 vInstanceTint;
layout(location = 7) flat out vec3 vBackdropClip;

mat3 affineNormalMatrix(mat4 m) {
    vec3 x = m[0].xyz;
    vec3 y = m[1].xyz;
    vec3 z = m[2].xyz;
    float xx = dot(x, x);
    float yy = dot(y, y);
    float zz = dot(z, z);
    float scale = (sqrt(xx) + sqrt(yy) + sqrt(zz)) / 3.0;
    return mat3(
        x * (scale / max(xx, 1e-8)),
        y * (scale / max(yy, 1e-8)),
        z * (scale / max(zz, 1e-8)));
}

void main() {
    mat4 im = mat4(inInst0, inInst1, inInst2, inInst3);
    int graphMode = int(pc.uGraphMode + 0.5);
    // Painted grass carries its authored RGB tint in the three always-zero affine
    // bottom-row slots. Grass has no LOD crossfade; other mesh types keep using
    // im[0].w for that metadata. Restore the matrix before any transform.
    vec3 instanceTint = vec3(im[0].w, im[1].w, im[2].w);
    bool paintedGrass = (graphMode & 32) != 0;
    bool backdropClip = (graphMode & 512) != 0;
    vBackdropClip = backdropClip ? instanceTint : vec3(0.0);
    // per-instance LOD crossfade code rides in the unused bottom-row element m30:
    // 0 = none, 1+p = incoming at progress p, -(1+p) = outgoing at progress p
    vFade = (paintedGrass || backdropClip) ? 0.0 : im[0].w;
    im[0].w = 0.0;
    im[1].w = 0.0;
    im[2].w = 0.0;
    vInstanceTint = paintedGrass ? instanceTint : vec3(1.0);
    mat3 normalTransform = affineNormalMatrix(im);
    if (pc.uWater > 2.5) {
        // Adanos tree impostor card: cylindrical (horizontal-only) billboard about the tree's
        // vertical axis, a continuous 8-way view index selects/blends two baked frames.
        // pos.xy = card offset (right, up) in local units, norm = local card center.
        mat3 rot = mat3(im);
        vec3 camBack = normalize(vec3(ubo.view[0].z, ubo.view[1].z, ubo.view[2].z));
        vec3 t = normalize(inverse(rot) * camBack);          // tree-local direction toward the camera
        vec3 th = vec3(t.x, 0.0, t.z);
        float tl = length(th);
        th = tl < 1e-4 ? vec3(0.0, 0.0, 1.0) : th / tl;
        vec3 right = vec3(th.z, 0.0, -th.x);                 // normalize(cross(up, t))
        vec3 lp = inNorm + right * inPos.x + vec3(0.0, inPos.y, 0.0);
        vec4 cwp = im * vec4(lp, 1.0);
        float vi = atan(th.x, th.z) * 4.0 / 3.14159265;
        vi = vi - 8.0 * floor(vi / 8.0);
        vWorldPos = cwp.xyz;
        vWorldNorm = normalize(normalTransform * normalize(vec3(th.x, 0.35, th.z)));
        vUV = vec2(inUV.x, 1.0 - inUV.y);
        vColor = vec4(vi, 0.0, 0.0, 1.0);
        vGrassFade = 1.0;
        gl_Position = ubo.proj * ubo.view * cwp;
        return;
    }
    if (pc.uWater > 1.5) {
        // octahedral impostor: pos = (corner xy, local radius), norm = local bounds center
        vec3 c = inNorm;
        float R = inPos.z;
        mat3 rot = mat3(im);
        float sc = (length(rot[0]) + length(rot[1]) + length(rot[2])) / 3.0;
        mat3 rn = mat3(rot[0] / sc, rot[1] / sc, rot[2] / sc);
        vec3 wc = (im * vec4(c, 1.0)).xyz;
        vec3 dW = normalize(ubo.camPos.xyz - wc);
        vec3 dL = normalize(transpose(rn) * dW); // local-space view direction (y up)
        vec3 rL = vec3(dL.z, 0.0, -dL.x);
        float rl = length(rL);
        rL = rl < 1e-4 ? vec3(1.0, 0.0, 0.0) : rL / rl;
        vec3 uL = cross(dL, rL);
        vec3 wr = rn * rL, wu = rn * uL;
        vec3 wpos = wc + (wr * inPos.x + wu * inPos.y) * (R * sc);
        vWorldPos = wpos;
        vWorldNorm = normalize(wr * inPos.x + wu * inPos.y + dW * 0.35);
        vUV = vec2(inUV.x, 1.0 - inUV.y);
        vColor = vec4(dL, 1.0); // local view dir for frame selection in the fragment shader
        vGrassFade = 1.0;
        gl_Position = ubo.proj * ubo.view * vec4(wpos, 1.0);
        return;
    }
    vec4 wp = im * vec4(inPos, 1.0);
    vec3 worldNormal = normalTransform * inNorm;
    if ((graphMode & 128) != 0) {
        // legacy (non-exact) trees: flat cards in the card's x/y plane around a shared camera-plane basis;
        // the rows of the view matrix are the camera's world-space right/up axes (no camera roll).
        vec3 center = inColor.yzw;
        vec2 cardOffset = (inPos - center).xy;
        vec3 centerWorld = (im * vec4(center, 1.0)).xyz;
        float scale = (length(im[0].xyz) + length(im[1].xyz) + length(im[2].xyz)) / 3.0;
        vec3 right = normalize(vec3(ubo.view[0].x, ubo.view[1].x, ubo.view[2].x));
        vec3 up = normalize(vec3(ubo.view[0].y, ubo.view[1].y, ubo.view[2].y));
        vec3 radial = right * cardOffset.x * scale + up * cardOffset.y * scale;
        wp = vec4(centerWorld + radial, 1.0);
        float rl = length(radial);
        vec3 baseNormal = normalTransform * inNorm;
        worldNormal = rl > 0.0001 ? normalize(baseNormal + radial / rl) : baseNormal;
    } else if ((graphMode & 64) != 0) {
        // SpeedTreeRT leaf cards share one camera-plane basis per tree in Adanos;
        // they are not independent look-at billboards aimed at the eye. Adanos
        // transforms the camera forward into tree-local space and builds yaw/pitch
        // axes there; only then does the instance matrix carry the card to world.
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
        vec3 offset = axisX * sourceOffset.x + axisY * sourceOffset.y + axisZ * sourceOffset.z;
        vec3 localPos = center + offset;
        wp = im * vec4(localPos, 1.0);
        // Adanos world.hlsl leaf path: n = authored normal + normalized camera-plane
        // card offset (the authored normal is kept when the offset vanishes). This
        // rounded-card normal is what gives dense canopies their bright outer edges.
        float rl = length(offset);
        vec3 localNormal = inNorm + (rl > 0.0001 ? offset / rl : vec3(0.0));
        worldNormal = normalize(normalTransform * localNormal);
    }

    vWorldPos = wp.xyz;
    vWorldNorm = worldNormal;
    // xcmsh UVs are pre-flipped during upload; invert them here to recover the
    // authored V. Embedded painted vegetation is not pre-flipped.
    vUV = vec2(inUV.x, paintedGrass ? inUV.y : 1.0 - inUV.y);
    vColor = inColor;
    // Adanos high vegetation tier: fade start is one third of the 150 m
    // grass distance, measured once from the plant's origin rather than per pixel.
    vGrassFade = paintedGrass
        ? 1.0 - smoothstep(50.0, 150.0, distance(im[3].xyz, ubo.camPos.xyz))
        : 1.0;
    gl_Position = ubo.proj * ubo.view * wp;
}
