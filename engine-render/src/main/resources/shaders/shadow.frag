#version 450

layout(set = 0, binding = 1) uniform sampler2D tex[4096];

layout(push_constant) uniform PC {
    mat4 lightVP;
    float alphaRef;
    float graphMode;
    float materialIndex;
    float grassFadeDistance;
} pc;

layout(location = 0) in vec2 vUV;
layout(location = 1) flat in float vGrassFade;

void main() {
    int graphMode = int(pc.graphMode + 0.5);
    int materialIndex = int(pc.materialIndex + 0.5);
    if ((graphMode & 32) != 0) {
        // Same ordered grass fade as the color pass: a plant must not keep casting
        // a full shadow after its visible geometry has dissolved.
        if (vGrassFade <= 0.0) discard;
        ivec2 bp = ivec2(gl_FragCoord.xy) & 3;
        int bayer[16] = int[16](0,8,2,10,12,4,14,6,3,11,1,9,15,7,13,5);
        float threshold = (float(bayer[bp.y * 4 + bp.x]) + 0.5) / 16.0;
        if (threshold >= vGrassFade) discard;
    }
    if (pc.alphaRef > 0.0) {
        float alpha = texture(tex[materialIndex], vUV).a;
        if ((graphMode & 4096) != 0) alpha *= 1.0 + max(textureQueryLod(tex[materialIndex], vUV).x, 0.0) * 0.25;
        if (alpha < pc.alphaRef) discard;
    }
}
