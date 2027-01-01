#version 450

// Final HDR composite: scene + bloom, exposure, ACES filmic tonemap and a
// small saturation grade. Output stays linear; the sRGB swapchain image performs
// the display encoding in the following copy pass.

layout(location = 0) in vec2 fragTexCoord;

layout(set = 0, binding = 0) uniform sampler2D sceneTex;
layout(set = 0, binding = 1) uniform sampler2D bloomTex;
layout(set = 0, binding = 2) uniform sampler2D wideBloomTex;

layout(push_constant) uniform PostPushConstants {
    float exposure;
    float bloomStrength;
    float saturation;
    float enabled;
} pc;

layout(location = 0) out vec4 outColour;

// Adanos post_dx12.hlsl's analytic AgX fit. Its result is display-encoded;
// this pipeline's composite target and screenshot path remain scene-linear, so
// main() converts the finished display value back through inverse sRGB and the
// single downstream display transfer reconstructs the same final signal.
vec3 agxDisplay(vec3 c) {
    const mat3 inset = mat3(
        0.842479062, 0.0423282423, 0.0423756549,
        0.0784336,   0.878468636,  0.0784336,
        0.0792237451,0.0791661275, 0.879142974);
    const mat3 outset = mat3(
         1.19687901, -0.0528968518, -0.0529716355,
        -0.0980208811, 1.15190313,  -0.0980434501,
        -0.0990297441,-0.0989611768,  1.15107367);
    const float minEv = -12.47393;
    const float maxEv = 4.026069;
    vec3 x = (clamp(log2(max(inset * c, vec3(1e-10))), minEv, maxEv) - minEv) / (maxEv - minEv);
    vec3 x2 = x * x;
    vec3 x4 = x2 * x2;
    vec3 shaped = 15.5 * x4 * x2 - 40.14 * x4 * x + 31.96 * x4
        - 6.868 * x2 * x + 0.4298 * x2 + 0.1191 * x - 0.00232;
    shaped = pow(max(shaped, vec3(0.0)), vec3(1.3)); // Adanos AgX look power (contrast), fitted to its Faring captures
    float luma = dot(shaped, vec3(0.2126, 0.7152, 0.0722));
    shaped = vec3(luma) + (shaped - vec3(luma)) * pc.saturation;
    return clamp(outset * shaped, 0.0, 1.0);
}

vec3 inverseSrgb(vec3 c) {
    vec3 low = c / 12.92;
    vec3 high = pow((c + 0.055) / 1.055, vec3(2.4));
    return mix(low, high, greaterThan(c, vec3(0.0031308)));
}

void main() {
    vec3 hdr = max(texture(sceneTex, fragTexCoord).rgb, vec3(0.0));
    if (pc.enabled < 0.5) {
        outColour = vec4(hdr, 1.0);
        return;
    }

    vec3 narrowBloom = max(texture(bloomTex, fragTexCoord).rgb, vec3(0.0));
    vec3 wideBloom = max(texture(wideBloomTex, fragTexCoord).rgb, vec3(0.0));
    vec3 bloom = narrowBloom * 0.65 + wideBloom * 0.85;
    // The bright pass is thresholded, so replacing the scene with that sparse residual
    // would darken every non-blooming pixel. Bloom is additional scattered energy here.
    hdr += bloom * clamp(pc.bloomStrength, 0.0, 1.0);
    vec3 display = agxDisplay(hdr * pc.exposure);
    outColour = vec4(inverseSrgb(display), 1.0);
}
