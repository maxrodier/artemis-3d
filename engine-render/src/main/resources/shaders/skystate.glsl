// Sky state shared by light.frag, world.frag and particle.vert (Adanos: adanosSkyState + adanosSunlight /
// adanosAmbientHigh / adanosAmbientLow, which fall back to the frame's own values when the sky is off).
// The including shader must, BEFORE the include, declare the CameraUBO as `ubo` (with env[2] = sky mode) and
//   #define SKYSTATE_BINDING <n>                 binding of the SkyStateUBO (set 0)
// and optionally, for shaders that need the sky/fog colour (light.frag, world.frag):
//   #define SKYSTATE_FOG
//   #define SKYVIEW_BINDING <n>                  binding of the sky-view LUT sampler (set 0)
//   (ubo.env must then have 10 vec4: env[9] = sun radius, sky exposure, fog-dir flag; env[7].xyz = sun direction)

layout(set = 0, binding = SKYSTATE_BINDING) uniform SkyStateUBO {
    vec4 v[8]; // 0 direct light, 1 ambient up, 2 ambient down, 3 horizon rgb + glow level, 4 sun-disc radiance
} skyState;

bool skyIsAtmosphere() { return ubo.env[2].w > 2.5; }
vec3 skySunLight(vec3 legacy)    { return skyIsAtmosphere() ? skyState.v[0].rgb : legacy; }
vec3 skyAmbientHigh(vec3 legacy) { return skyIsAtmosphere() ? skyState.v[1].rgb : legacy; }
vec3 skyAmbientLow(vec3 legacy)  { return skyIsAtmosphere() ? skyState.v[2].rgb : legacy; }

#ifdef SKYSTATE_FOG
layout(set = 0, binding = SKYVIEW_BINDING) uniform sampler2D atmoSkyView; // 256x128 RGBA16F, U repeat / V clamp; rgb = pi*L, a = sun share

// render space (x east, y north, z up) -> atmosphere space (y up): (x, z, -y), a pure rotation about the x axis
vec3 toAtm(vec3 d) { return vec3(d.x, d.z, -d.y); }

vec4 atmoSkyLut(vec3 dirRender) {
    vec3 a = toAtm(dirRender);
    float lat = asin(clamp(-a.y, -1.0, 1.0));
    float s = sign(lat) * sqrt(abs(lat) / 1.57079633);
    float v = clamp(s * 0.5 + 0.5, 0.5 / 128.0, 1.0 - 0.5 / 128.0);
    vec4 sv = textureLod(atmoSkyView, vec2(atan(a.z, a.x) / 6.28318531 + 0.5, v), 0.0);
    // Adanos' clear sky is bluer than the plain single-medium LUT: a saturation lift fitted to its sunny-day zenith/horizon
    float sl = dot(sv.rgb, vec3(0.2126, 0.7152, 0.0722));
    sv.rgb = max(vec3(sl) + (sv.rgb - vec3(sl)) * 1.62, vec3(0.0));
    return sv;
}

// what is brighter than 0.6 * level grows only with its logarithm (keeps a low sun orange instead of white)
vec3 easeSkyGlow(vec3 color, float level) {
    float glow = dot(color, vec3(0.2126, 0.7152, 0.0722));
    float knee = 0.6 * level, span = level - knee;
    if (level <= 0.0 || glow <= knee) return color;
    return color * ((knee + span * log(1.0 + (glow - knee) / span)) / glow);
}

// The sky as drawn: the view direction is flattened onto the horizon below it.
vec3 atmosphereRadiance(vec3 dir) {
    vec3 flatDir = normalize(vec3(dir.x + 1e-5, dir.y, max(dir.z, 0.0)));
    return easeSkyGlow(atmoSkyLut(flatDir).rgb * ubo.env[9].y, skyState.v[3].w);
}

// Fog colour towards a world position (Adanos adanosFogBody, clear-sky subset):
//  * below the horizon the direction is MIRRORED upwards (flattening it took the sun's halo itself and drew a
//    glowing column under the sun on hills hiding it); near fog samples up to ~12 deg above the horizon;
//  * the glow is capped at 1.5x the horizon average, the cap fading out over the outer 40 % of the fog range;
//  * once the sun has set the air down here lies in the Earth's shadow: only the sky ambient is scattered.
vec3 atmoFogColor(vec3 wp) {
    const vec3 luma = vec3(0.2126, 0.7152, 0.0722);
    vec3 d = wp - ubo.camPos.xyz;
    float dist = length(d);
    vec3 dir = d / max(dist, 1e-4);
    float earth = clamp((0.005 - normalize(ubo.env[7].xyz).z) / 0.0225, 0.0, 1.0);
    float edge = max(ubo.fogParams.y * 0.85, 1.0);
    float nearness = 1.0 - clamp(dist / edge, 0.0, 1.0);
    float mirror = 0.02 + 0.2 * (1.0 - earth) * nearness * nearness;
    vec3 view = normalize(vec3(dir.x + 1e-5, dir.y, mirror + abs(dir.z - mirror)));
    vec4 s = atmoSkyLut(view);
    vec3 color = easeSkyGlow(s.rgb * ubo.env[9].y, skyState.v[3].w);
    float glow = dot(color, luma), cap = 1.5 * dot(skyState.v[3].rgb * ubo.env[9].y, luma);
    if (glow > cap) {
        float keep = clamp((1.0 - nearness - 0.6) / 0.4, 0.0, 1.0);
        keep = keep * keep * (3.0 - 2.0 * keep);
        color *= cap / glow + (1.0 - cap / glow) * keep;
    }
    if (earth > 0.0) color = mix(color, min(skyState.v[1].rgb, color), earth * s.a);
    return color;
}

// Adanos adanosFogBody distance model (clear-sky subset): exponential height fog, optical depth
//   density * exp(-(eye.z - ref) / H) * max(0, dist - start) * (1 - exp(-x)) / x,  x = dz / H
// alpha = 1 - exp(-depth), then the view edge (smoothstep(.85 R, R, dist), R = ubo.fogParams.y) dissolves into the haze.
// env[6].y = density (1/m, 0 = legacy linear fog), env[6].z = scale height (m), env[6].w = reference height (m), env[9].w = start (m).
bool adanosFogOn() { return ubo.env[6].y > 0.0; }
float adanosFogAmount(vec3 wp) {
    vec3 d = wp - ubo.camPos.xyz;
    float dist = length(d);
    float H = max(ubo.env[6].z, 1.0);
    float x = d.z / H;
    float profile = abs(x) > 1e-3 ? (1.0 - exp(-x)) / x : 1.0 - x * 0.5;
    float depth = ubo.env[6].y * exp(-(ubo.camPos.z - ubo.env[6].w) / H) * max(0.0, dist - ubo.env[9].w) * profile;
    float R = max(ubo.fogParams.y, 1.0);
    return max(clamp(1.0 - exp(-depth), 0.0, 1.0), smoothstep(0.85 * R, R, dist));
}
#endif
