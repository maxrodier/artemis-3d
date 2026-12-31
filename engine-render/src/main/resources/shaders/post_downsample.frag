#version 450

// Simple 2x downsample for the wider bloom mip level.

layout(location = 0) in vec2 fragTexCoord;
layout(set = 0, binding = 0) uniform sampler2D inputTex;
layout(push_constant) uniform PostPushConstants {
    float unused0;
    float unused1;
    float unused2;
    float unused3;
} pc;
layout(location = 0) out vec4 outColour;

void main() {
    vec2 texel = 1.0 / vec2(textureSize(inputTex, 0));
    vec3 sum =
        texture(inputTex, fragTexCoord + texel * vec2(-0.5, -0.5)).rgb +
        texture(inputTex, fragTexCoord + texel * vec2( 0.5, -0.5)).rgb +
        texture(inputTex, fragTexCoord + texel * vec2(-0.5,  0.5)).rgb +
        texture(inputTex, fragTexCoord + texel * vec2( 0.5,  0.5)).rgb;
    outColour = vec4(sum * 0.25, 1.0);
}
