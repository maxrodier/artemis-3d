#version 450

// Bright-pass filter and 2x downsample for the bloom chain.
// pc.x = brightness threshold in linear HDR units.

layout(location = 0) in vec2 fragTexCoord;

layout(set = 0, binding = 0) uniform sampler2D sceneTex;

layout(push_constant) uniform PostPushConstants {
    float threshold;
    float unused0;
    float unused1;
    float unused2;
} pc;

layout(location = 0) out vec4 outColour;

vec3 bright(vec3 c) {
    c = min(max(c, vec3(0.0)), vec3(16.0)); // clamp fireflies; they otherwise dominate the blur
    float peak = max(c.r, max(c.g, c.b));
    float w = max(peak - pc.threshold, 0.0) / max(peak, 1e-4);
    return c * w;
}

void main() {
    vec2 texel = 1.0 / vec2(textureSize(sceneTex, 0));
    vec3 sum =
        bright(texture(sceneTex, fragTexCoord + texel * vec2(-0.5, -0.5)).rgb) +
        bright(texture(sceneTex, fragTexCoord + texel * vec2( 0.5, -0.5)).rgb) +
        bright(texture(sceneTex, fragTexCoord + texel * vec2(-0.5,  0.5)).rgb) +
        bright(texture(sceneTex, fragTexCoord + texel * vec2( 0.5,  0.5)).rgb);
    outColour = vec4(sum * 0.25, 1.0);
}
