#version 450

#define SMAA_INCLUDE_VS 0
#include "smaa_common.glsl"

layout(location = 0) in vec2 uv;
layout(location = 1) in vec4 offsets;
layout(set = 0, binding = 0) uniform sampler2D colorTex;
layout(set = 0, binding = 1) uniform sampler2D weightsTex;
layout(location = 0) out vec4 outColour;

void main() {
    outColour = SMAANeighborhoodBlendingPS(uv, offsets, colorTex, weightsTex);
}
