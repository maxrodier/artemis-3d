#version 450
#extension GL_GOOGLE_include_directive : require
#include "atmosphere.glsl"

// 8x1 RGBA32F "sky state" (Adanos SkyState equivalent), one fragment per texel. The result is copied on
// the GPU into a uniform buffer that light.frag / world.frag / particle.vert read the same frame.
//  0 direct light colour at the camera: golden sun + moonlight                     (Adanos skyState[0])
//  1 ambient light on an up-facing surface: sky irradiance, floored by the night floor (skyState[1])
//  2 ambient light on a down-facing surface: ground albedo * horizontal light       (skyState[2])
//  3 rgb mean horizon radiance (fog / glow cap), a = easeSkyGlow level              (skyState[3])
//  4 sun-disc radiance (raw transmittance * w_sun * disc gain, horizon fade)
//  5..7 reserved (0)
layout(location = 0) out vec4 outColor;

const vec3 LUMA = vec3(0.2126, 0.7152, 0.0722);

// Surfaces take the low sun orange-gold, not red: the blue/green channels are floored relative to red and
// the luminance is preserved (Adanos goldenSun; same idea, own code).
vec3 goldenSun(vec3 c) {
    vec3 g = vec3(c.r, max(c.g, 0.45 * c.r), max(c.b, 0.12 * c.r));
    return g * (dot(c, LUMA) / max(dot(g, LUMA), 1e-12));
}

vec3 sunTransmittance(vec3 d) {
    float r = GROUND_R + atmo.params.x;
    float muH = -sqrt(max(0.0, 1.0 - (GROUND_R * GROUND_R) / (r * r)));
    return transmittanceToNoGround(r, max(d.y, muH + 0.002)) * smoothstep(-0.03, 0.02, d.y);
}

vec3 moonLight() {
    // Moonlight uses the same atmospheric transmittance as the sun; the normalized tint replaces the sun's golden grade.
    return atmo.moonDir.w * atmo.moonTint.rgb * sunTransmittance(atmo.moonDir.xyz);
}

// cosine-weighted irradiance of the sky-view LUT's upper hemisphere (stored radiance is pi * L)
vec3 skyIrradianceUp() {
    vec3 sum = vec3(0.0);
    for (int s = 0; s < 512; s++) {
        int a = s % 32, b = s / 32;
        float phi = 2.0 * PI * (float(a) + 0.5) / 32.0;
        float cosTheta = (float(b) + 0.5) / 16.0;
        float sinTheta = sqrt(1.0 - cosTheta * cosTheta);
        sum += skyRadianceAtmo(vec3(sinTheta * cos(phi), cosTheta, sinTheta * sin(phi))) * cosTheta;
    }
    return sum * (2.0 * PI / 512.0) / PI; // d(omega) = 2 pi / N
}

vec3 horizonAverage() {
    vec3 sum = vec3(0.0);
    for (int k = 0; k < 8; k++) {
        float az = float(k) * PI / 4.0;
        sum += skyRadianceAtmo(normalize(vec3(cos(az), 0.02, sin(az)))) / 8.0;
    }
    return sum;
}

void main() {
    int i = int(gl_FragCoord.x);
    vec3 sunDirect = goldenSun(atmo.sunDir.w * sunTransmittance(atmo.sunDir.xyz));
    vec3 result = vec3(0.0);
    float alpha = 1.0;
    if (i == 0) {
        result = sunDirect + moonLight();
    } else if (i == 1) {
        result = max(skyIrradianceUp(), atmo.nightFloor.rgb);
    } else if (i == 2) {
        // ground bounce: albedo * the light a horizontal surface receives (sky + direct); floor = half the night floor
        vec3 horizontal = skyIrradianceUp() + sunDirect * clamp(atmo.sunDir.y, 0.0, 1.0)
            + moonLight() * clamp(atmo.moonDir.y, 0.0, 1.0);
        result = max(atmo.params.y * horizontal, atmo.nightFloor.rgb * 0.5);
    } else if (i == 3) {
        result = horizonAverage();
        float sunY = atmo.sunDir.y;
        float lowSun = (1.0 - smoothstep(0.0, 0.25, sunY)) * (1.0 - smoothstep(0.2, 0.3, -sunY));
        alpha = lowSun > 0.05 ? 0.6 * dot(result, LUMA) / (lowSun * lowSun) : 0.0;
    } else if (i == 4) {
        result = atmo.sunDir.w * sunTransmittance(atmo.sunDir.xyz) * atmo.nightFloor.w; // w = disc gain
    }
    outColor = vec4(result, alpha);
}
