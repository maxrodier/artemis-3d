#version 450

layout(set = 0, binding = 1) uniform sampler2D tex;

layout(push_constant) uniform PC {
    mat4 lightVP;
    float alphaRef;
    float graphMode;
} pc;

layout(location = 0) in vec2 vUV;

void main() {
    if (pc.alphaRef > 0.0 && texture(tex, vUV).a < pc.alphaRef) discard;
}
