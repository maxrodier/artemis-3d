#version 450
#extension GL_GOOGLE_include_directive : require
#include "atmosphere.glsl"

layout(location = 0) out vec4 outColor;

void main() {
    vec2 uv = gl_FragCoord.xy / TRANSMITTANCE_SIZE;
    float H = sqrt(TOP_R * TOP_R - GROUND_R * GROUND_R);
    float rho = H * uv.y;
    float r = sqrt(rho * rho + GROUND_R * GROUND_R);
    float dMin = TOP_R - r, dMax = rho + H;
    float d = dMin + uv.x * (dMax - dMin);
    float mu = d == 0.0 ? 1.0 : clamp((H * H - rho * rho - d * d) / (2.0 * r * d), -1.0, 1.0);
    float rayLength = sphereDistance(r, mu, TOP_R);
    vec3 depth = vec3(0.0);
    const int STEPS = 40;
    for (int i = 0; i < STEPS; i++) {
        float t = (float(i) + 0.5) / float(STEPS) * rayLength;
        float height = sqrt(r * r + t * t + 2.0 * r * mu * t) - GROUND_R;
        depth += mediumAt(height).extinction * (rayLength / float(STEPS));
    }
    outColor = vec4(exp(-depth), 1.0);
}
