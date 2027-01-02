// SMAA 1x configuration shared by the three passes (reference: https://github.com/iryoku/smaa, commit 71c806a).
// Texture coordinates have their origin at the top left, as in Direct3D, so no Y flip is needed.
layout(push_constant) uniform Metrics { vec4 rtMetrics; }; // 1/w, 1/h, w, h

#define SMAA_RT_METRICS rtMetrics
#define SMAA_GLSL_4
#define SMAA_PRESET_HIGH
#include "smaa/SMAA.hlsl"
