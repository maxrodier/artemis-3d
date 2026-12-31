// Shared atmosphere model (Hillaire, EGSR 2020). Units: kilometres. Y-UP atmosphere space.
// Included by atmo_transmittance / atmo_multiscatter / atmo_skyview / atmo_state (.frag).
// Radiance convention: the sky-view LUT stores pi * L(w): a uniform sky of stored value S lights an
// up-facing surface with E = S, i.e. the scene's  albedo * light  convention (see Environment.LIGHT_PI).

const float PI = 3.14159265358979;
const float GROUND_R = 6360.0;
const float TOP_R = 6460.0;
const vec3  RAYLEIGH_SCAT = vec3(5.802, 13.558, 33.1) * 1e-3;   // per km, at sea level
const float MIE_SCAT = 3.996e-3;
const float MIE_EXT  = 4.40e-3;
const vec3  OZONE_ABS = vec3(0.650, 1.881, 0.085) * 1e-3;
const vec2  TRANSMITTANCE_SIZE = vec2(256.0, 64.0);
const vec2  MULTISCATTER_SIZE  = vec2(32.0, 32.0);
const vec2  SKYVIEW_SIZE       = vec2(256.0, 128.0);

layout(set = 0, binding = 0) uniform AtmosphereUBO {
    vec4 sunDir;     // xyz unit vector toward the sun (ATMOSPHERE space, y up); w = sun illuminance scale w_sun
    vec4 moonDir;    // xyz unit vector toward the moon (atmosphere space); w = moon illuminance scale (0 = no moon light)
    vec4 moonTint;   // rgb moonlight colour, luminance normalised to 1
    vec4 params;     // x camera altitude above sea level (km), y ground albedo, z night sky glow share, w aerosol (Mie) density scale
    vec4 nightFloor; // rgb night ambient floor (already pi-scaled light units)
} atmo;
layout(set = 0, binding = 1) uniform sampler2D transmittanceLut;
layout(set = 0, binding = 2) uniform sampler2D multiScatterLut;
layout(set = 0, binding = 3) uniform sampler2D skyViewLut;

struct Medium { vec3 scattering; vec3 extinction; vec3 rayleigh; float mie; };

Medium mediumAt(float h) {
    float rayleighD = exp(-h / 8.0);
    float mieD = exp(-h / 1.2);
    float ozoneD = max(0.0, 1.0 - abs(h - 25.0) / 15.0);
    Medium m;
    m.rayleigh = RAYLEIGH_SCAT * rayleighD;
    m.mie = MIE_SCAT * mieD * atmo.params.w;
    m.scattering = m.rayleigh + vec3(m.mie);
    m.extinction = m.rayleigh + vec3(MIE_EXT * mieD * atmo.params.w) + OZONE_ABS * ozoneD;
    return m;
}

// Distance along a ray from radius r with cosine mu to the sphere of the given radius, or -1.
float sphereDistance(float r, float mu, float radius) {
    float d = r * r * (mu * mu - 1.0) + radius * radius;
    if (d < 0.0) return -1.0;
    float s = sqrt(d);
    float nearT = -r * mu - s, farT = -r * mu + s;
    return nearT > 0.0 ? nearT : (farT > 0.0 ? farT : -1.0);
}

bool hitsGround(float r, float mu) {
    return mu < 0.0 && r * r * (mu * mu - 1.0) + GROUND_R * GROUND_R >= 0.0;
}

// Bruneton transmittance parameterisation: (r, mu) -> uv.
vec2 transmittanceUv(float r, float mu) {
    float H = sqrt(TOP_R * TOP_R - GROUND_R * GROUND_R);
    float rho = sqrt(max(0.0, r * r - GROUND_R * GROUND_R));
    float d = max(0.0, -r * mu + sqrt(max(0.0, r * r * (mu * mu - 1.0) + TOP_R * TOP_R)));
    float dMin = TOP_R - r, dMax = rho + H;
    return vec2((d - dMin) / (dMax - dMin), rho / H);
}

// Transmittance from radius r toward direction cosine mu to the top of the atmosphere (0 if the ground blocks it).
vec3 transmittanceTo(float r, float mu) {
    if (hitsGround(r, mu)) return vec3(0.0);
    return textureLod(transmittanceLut, transmittanceUv(r, mu), 0.0).rgb;
}

// Same, ignoring the ground: used for the direct light colour so it fades smoothly through the horizon.
vec3 transmittanceToNoGround(float r, float mu) {
    return textureLod(transmittanceLut, transmittanceUv(r, mu), 0.0).rgb;
}

vec3 multiScatter(float r, float sunMu) {
    vec2 uv = vec2(sunMu * 0.5 + 0.5, clamp((r - GROUND_R) / (TOP_R - GROUND_R), 0.0, 1.0));
    return textureLod(multiScatterLut, (uv * (MULTISCATTER_SIZE - 1.0) + 0.5) / MULTISCATTER_SIZE, 0.0).rgb;
}

float rayleighPhase(float c) { return 3.0 / (16.0 * PI) * (1.0 + c * c); }

float miePhase(float c) { // Cornette-Shanks, g = 0.8
    const float g = 0.8, g2 = g * g;
    return 3.0 / (8.0 * PI) * (1.0 - g2) * (1.0 + c * c) / ((2.0 + g2) * pow(max(1e-4, 1.0 + g2 - 2.0 * g * c), 1.5));
}

// Sky-view LUT: u = azimuth, v = latitude with texel density concentrated at the horizon. v = 0 is the zenith.
vec3 skyViewDirection(vec2 uv) {
    float azimuth = (uv.x - 0.5) * 2.0 * PI;
    float s = uv.y * 2.0 - 1.0;
    float latitude = sign(s) * s * s * PI * 0.5;
    return vec3(cos(latitude) * cos(azimuth), -sin(latitude), cos(latitude) * sin(azimuth));
}

vec2 skyViewUv(vec3 dir) {
    float latitude = asin(clamp(-dir.y, -1.0, 1.0));
    float s = sign(latitude) * sqrt(abs(latitude) / (PI * 0.5));
    float edge = 0.5 / SKYVIEW_SIZE.y;
    return vec2(atan(dir.z, dir.x) / (2.0 * PI) + 0.5, clamp(s * 0.5 + 0.5, edge, 1.0 - edge));
}

vec3 skyRadianceAtmo(vec3 dir) { return textureLod(skyViewLut, skyViewUv(dir), 0.0).rgb; }
