#version 450
#extension GL_GOOGLE_include_directive : require
#include "atmosphere.glsl"

layout(location = 0) out vec4 outColor;

// Second-order isotropic multiple scattering transfer per (sun zenith cosine, altitude); Hillaire section 5.5.
void main() {
    vec2 uv = floor(gl_FragCoord.xy) / (MULTISCATTER_SIZE - 1.0);
    float sunMu = uv.x * 2.0 - 1.0;
    float r = GROUND_R + max(0.01, uv.y * (TOP_R - GROUND_R));
    vec3 sun = vec3(sqrt(clamp(1.0 - sunMu * sunMu, 0.0, 1.0)), sunMu, 0.0);
    vec3 luminance = vec3(0.0), transfer = vec3(0.0);
    const int DIRS = 8;
    for (int i = 0; i < DIRS; i++) {
        for (int j = 0; j < DIRS; j++) {
            float phi = 2.0 * PI * (float(i) + 0.5) / float(DIRS);
            float cosTheta = 1.0 - 2.0 * (float(j) + 0.5) / float(DIRS);
            float sinTheta = sqrt(1.0 - cosTheta * cosTheta);
            vec3 dir = vec3(sinTheta * cos(phi), cosTheta, sinTheta * sin(phi));
            float ground = hitsGround(r, dir.y) ? sphereDistance(r, dir.y, GROUND_R) : -1.0;
            float rayLength = ground > 0.0 ? ground : sphereDistance(r, dir.y, TOP_R);
            vec3 throughput = vec3(1.0), l = vec3(0.0), f = vec3(0.0);
            const int STEPS = 20;
            for (int k = 0; k < STEPS; k++) {
                float dt = rayLength / float(STEPS);
                float t = (float(k) + 0.5) * dt;
                vec3 p = vec3(0.0, r, 0.0) + dir * t;
                float pr = length(p);
                Medium m = mediumAt(pr - GROUND_R);
                vec3 segment = exp(-m.extinction * dt);
                vec3 integral = (1.0 - segment) / max(m.extinction, vec3(1e-6));
                vec3 sunLight = transmittanceTo(pr, dot(p, sun) / pr) / (4.0 * PI);
                l += throughput * m.scattering * sunLight * integral;
                f += throughput * m.scattering * integral;
                throughput *= segment;
            }
            if (ground > 0.0) {
                vec3 p = vec3(0.0, r, 0.0) + dir * ground;
                vec3 n = normalize(p);
                l += throughput * transmittanceTo(GROUND_R, dot(n, sun)) * clamp(dot(n, sun), 0.0, 1.0) * atmo.params.y / PI;
            }
            luminance += l / float(DIRS * DIRS);
            transfer += f / float(DIRS * DIRS);
        }
    }
    outColor = vec4(luminance / (1.0 - transfer), 1.0);
}
