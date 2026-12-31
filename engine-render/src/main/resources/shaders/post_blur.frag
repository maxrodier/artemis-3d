#version 450

// Separable Gaussian blur for the half-resolution bloom texture.
// pc.xy = sample step in UV units (horizontal or vertical).

layout(location = 0) in vec2 fragTexCoord;

layout(set = 0, binding = 0) uniform sampler2D bloomTex;

layout(push_constant) uniform PostPushConstants {
    float stepX;
    float stepY;
    float unused0;
    float unused1;
} pc;

layout(location = 0) out vec4 outColour;

void main() {
    vec2 stepUv = vec2(pc.stepX, pc.stepY);
    vec3 sum = texture(bloomTex, fragTexCoord).rgb * 0.2270270270;
    vec2 o1 = stepUv * 1.3846153846;
    vec2 o2 = stepUv * 3.2307692308;
    sum += (texture(bloomTex, fragTexCoord + o1).rgb + texture(bloomTex, fragTexCoord - o1).rgb) * 0.3162162162;
    sum += (texture(bloomTex, fragTexCoord + o2).rgb + texture(bloomTex, fragTexCoord - o2).rgb) * 0.0702702703;
    outColour = vec4(sum, 1.0);
}
