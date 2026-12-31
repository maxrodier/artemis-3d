#version 450
#extension GL_GOOGLE_include_directive : require

// Procedural precipitation: no vertex buffers. Particles live in a box that wraps around the camera;
// position = hash(instance) + velocity * time. mode 0 = rain streaks, 1 = snow flakes.
layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 sunDir;
    vec4 sunColor;
    vec4 camPos;         // w = seconds
    vec4 fogColor;
    vec4 fogParams;
    vec4 zones[588];
    vec4 shadowPad[14];
    vec4 env[7];         // [0] sky ambient, [4] rain,snow,wet,snowCover, [5] overcast,-,wind xy, [6] indoor
} ubo;

#define SKYSTATE_BINDING 5
#include "skystate.glsl"

layout(push_constant) uniform PC {
    float mode;
    float count;
} pc;

layout(location = 0) out vec2 vUV;
layout(location = 1) out float vAlpha;
layout(location = 2) out vec3 vTint;
layout(location = 3) out float vMode;

float hash(float n) { return fract(sin(n * 127.1) * 43758.5453); }

void main() {
    const vec2 corners[6] = vec2[6](vec2(-1, -1), vec2(1, -1), vec2(1, 1), vec2(-1, -1), vec2(1, 1), vec2(-1, 1));
    vec2 corner = corners[gl_VertexIndex % 6];
    float id = float(gl_InstanceIndex);
    bool snow = pc.mode > 0.5;
    float intensity = snow ? ubo.env[4].y : ubo.env[4].x;

    float h0 = hash(id + 1.0), h1 = hash(id * 1.7 + 3.0), h2 = hash(id * 2.3 + 7.0), h3 = hash(id * 3.1 + 11.0);
    vec3 box = snow ? vec3(32.0, 32.0, 20.0) : vec3(36.0, 36.0, 24.0);
    vec2 wind = vec2(ubo.env[5].z, ubo.env[5].w);
    float t = ubo.camPos.w;
    vec3 vel = snow ? vec3(wind * 0.5, -1.3 - h3 * 0.7) : vec3(wind * 2.5, -(9.0 + h3 * 3.0));

    vec3 p = vec3(h0, h1, h2) * box + vel * t;
    if (snow) p.xy += vec2(sin(t * 0.9 + h0 * 40.0), cos(t * 0.7 + h1 * 40.0)) * 0.35;
    vec3 c = ubo.camPos.xyz;
    p = mod(p - c, box) - box * 0.5 + c;

    float d = length(p - c);
    float fade = smoothstep(0.5, 2.0, d) * (1.0 - smoothstep(0.55, 0.95, d / (box.x * 0.5)));
    float visible = step(h3, intensity) * (1.0 - clamp(ubo.env[6].x * 1.5, 0.0, 1.0));
    float alpha = (snow ? 0.8 : 0.22) * fade * visible;

    vec3 pos;
    if (snow) {
        vec3 r = vec3(ubo.view[0][0], ubo.view[1][0], ubo.view[2][0]);
        vec3 u = vec3(ubo.view[0][1], ubo.view[1][1], ubo.view[2][1]);
        float size = 0.022 + 0.03 * h1;
        pos = p + (r * corner.x + u * corner.y) * size;
    } else {
        vec3 dir = normalize(vel);
        vec3 side = normalize(cross(dir, p - c));
        pos = p + side * corner.x * 0.011 + dir * corner.y * 0.32;
    }
    vUV = corner;
    vAlpha = alpha;
    vMode = pc.mode;
    // lit by the current light level: dim at night, bright by day
    vec3 light = skyAmbientHigh(ubo.env[0].rgb) * 1.5 + skySunLight(ubo.sunColor.rgb) * 0.12;
    vTint = snow ? clamp(light * vec3(1.0, 1.02, 1.08), 0.02, 1.2) : clamp(light * vec3(0.9, 0.95, 1.05), 0.02, 1.0);
    gl_Position = alpha > 0.002 ? ubo.proj * ubo.view * vec4(pos, 1.0) : vec4(2.0, 2.0, 2.0, 1.0);
}
