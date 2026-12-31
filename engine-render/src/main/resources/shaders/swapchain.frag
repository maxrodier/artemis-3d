#version 450

layout(location = 0) in vec2 fragTexCoord;

layout(set = 0, binding = 0) uniform sampler2D texSampler;

layout(location = 0) out vec4 outColour;

void main() {
    // gamma-space pipeline like the original D3D9 renderer: textures are sampled
    // raw (no sRGB decode), lighting is applied in gamma space, output as-is
    outColour = texture(texSampler, fragTexCoord);
}