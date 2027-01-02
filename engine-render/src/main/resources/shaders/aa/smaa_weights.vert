#version 450

#define SMAA_INCLUDE_PS 0
#include "smaa_common.glsl"

layout(location = 0) out vec2 uv;
layout(location = 1) out vec2 pixcoord;
layout(location = 2) out vec4 offsets[3];

void main() {
    uv = vec2((gl_VertexIndex << 1) & 2, gl_VertexIndex & 2);
    gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
    SMAABlendingWeightCalculationVS(uv, pixcoord, offsets);
}
