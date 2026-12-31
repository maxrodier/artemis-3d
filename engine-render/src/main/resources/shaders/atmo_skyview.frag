#version 450
#extension GL_GOOGLE_include_directive : require
#include "atmosphere.glsl"

layout(location = 0) out vec4 outColor;

const int ATMO_DUSK_GRADE = 1; // Adanos-style twilight grading (Adanos grades by default: plain Hillaire twilight is mauve); 0 = pure physics

void main() {
    vec3 dir = skyViewDirection(floor(gl_FragCoord.xy) / SKYVIEW_SIZE + 0.5 / SKYVIEW_SIZE);
    vec3 sun = atmo.sunDir.xyz, moon = atmo.moonDir.xyz;
    float wSun = atmo.sunDir.w, wMoon = atmo.moonDir.w;
    float r = GROUND_R + atmo.params.x;
    float ground = hitsGround(r, dir.y) ? sphereDistance(r, dir.y, GROUND_R) : -1.0;
    float rayLength = ground > 0.0 ? ground : sphereDistance(r, dir.y, TOP_R);
    float c = dot(dir, sun), rayP = rayleighPhase(c), mieP = miePhase(c);
    float cm = dot(dir, moon), mRayP = rayleighPhase(cm), mMieP = miePhase(cm);
    vec3 throughput = vec3(1.0), l = vec3(0.0), lSun = vec3(0.0);
    const int STEPS = 32;
    float previous = 0.0;
    for (int k = 0; k < STEPS; k++) {
        float t = rayLength * pow((float(k) + 1.0) / float(STEPS), 2.0); // denser near the camera
        float dt = t - previous;
        vec3 p = vec3(0.0, r, 0.0) + dir * (previous + dt * 0.5);
        previous = t;
        float pr = length(p), sunMu = dot(p, sun) / pr;
        Medium m = mediumAt(pr - GROUND_R);
        vec3 segment = exp(-m.extinction * dt);
        vec3 integral = (1.0 - segment) / max(m.extinction, vec3(1e-6));
        vec3 sunLight = transmittanceTo(pr, sunMu);
        vec3 bySun = ((m.rayleigh * rayP + vec3(m.mie * mieP)) * sunLight + m.scattering * multiScatter(pr, sunMu)) * wSun;
        vec3 scattered = bySun;
        if (wMoon > 0.0) {
            float moonMu = dot(p, moon) / pr;
            scattered += ((m.rayleigh * mRayP + vec3(m.mie * mMieP)) * transmittanceTo(pr, moonMu)
                + m.scattering * multiScatter(pr, moonMu)) * wMoon * atmo.moonTint.rgb;
        }
        l += throughput * scattered * integral;
        lSun += throughput * bySun * integral;
        throughput *= segment;
    }
    if (ground > 0.0) { // Lambertian ground lit by the sun/moon and (approximately) the multiply scattered sky
        vec3 p = vec3(0.0, r, 0.0) + dir * ground;
        vec3 n = normalize(p);
        float sMu = dot(n, sun), mMu = dot(n, moon);
        vec3 groundSun = throughput * atmo.params.y / PI
            * (transmittanceTo(GROUND_R, sMu) * clamp(sMu, 0.0, 1.0) + multiScatter(GROUND_R, sMu) * PI) * wSun;
        l += groundSun + throughput * atmo.params.y / PI
            * (transmittanceTo(GROUND_R, mMu) * clamp(mMu, 0.0, 1.0) + multiScatter(GROUND_R, mMu) * PI) * wMoon * atmo.moonTint.rgb;
        lSun += groundSun;
    }
    if (ATMO_DUSK_GRADE != 0) {
        float under = -sun.y;
        if (under > 0.0) {
            const vec3 luma = vec3(0.2126, 0.7152, 0.0722);
            float towardsSun = dot(dir, normalize(vec3(sun.x, 0.0, sun.z) + vec3(1e-6, 0.0, 0.0))), up = clamp(dir.y, 0.0, 1.0);
            float blueHour = smoothstep(0.0, 0.13, under) * (1.0 - smoothstep(0.3, 0.9, towardsSun));
            float belt = smoothstep(0.005, 0.03, under) * (1.0 - smoothstep(0.06, 0.13, under)) * smoothstep(0.2, 0.7, -towardsSun);
            float pink = belt * smoothstep(0.03, 0.1, up) * (1.0 - smoothstep(0.16, 0.34, up));
            vec3 tint = mix(vec3(1.0), vec3(0.6, 0.86, 1.32), blueHour);
            tint = mix(tint, vec3(1.25, 0.82, 0.9), pink);
            vec3 graded = lSun * tint;
            float shadow = 1.0 - 0.35 * belt * (1.0 - smoothstep(0.02, 0.08, up));
            vec3 dusk = graded * (dot(lSun, luma) / max(dot(graded, luma), 1e-12) * shadow);
            l += dusk - lSun;
            lSun = dusk;
        }
    }
    float low = 1.0 - clamp(dir.y, 0.0, 1.0);
    l += atmo.nightFloor.rgb * atmo.params.z / PI * (ground > 0.0 ? atmo.params.y : (1.0 + 0.8 * low * low * low) / 1.08);
    // alpha: the sun's share of the radiance (rest = moon + night glow); used by the fog's Earth-shadow term
    const vec3 luma = vec3(0.2126, 0.7152, 0.0722);
    float total = dot(l, luma);
    outColor = vec4(l * PI, total > 0.0 ? clamp(dot(lSun, luma) / total, 0.0, 1.0) : 1.0);
}
