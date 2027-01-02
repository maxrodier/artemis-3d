#version 450

#include "srgb.glsl"

vec4 encodedTexture(sampler2D tex, vec2 coord) {
    return vec4(linearToSrgb(texture(tex, coord).rgb), 1.0);
}
// SMAA luma edge detection needs gamma-encoded color, and reads it only through texture().
#define texture(tex, coord) encodedTexture(tex, coord)

#define SMAA_INCLUDE_VS 0
#include "smaa_common.glsl"

layout(location = 0) in vec2 uv;
layout(location = 1) in vec4 offsets[3];
layout(set = 0, binding = 0) uniform sampler2D colorTex;
layout(location = 0) out vec2 outEdges;

void main() {
    outEdges = SMAALumaEdgeDetectionPS(uv, offsets, colorTex);
}
