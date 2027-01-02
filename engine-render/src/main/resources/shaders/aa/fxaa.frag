#version 450

// Compact implementation of the FXAA 3.11 quality algorithm (Timothy Lottes):
// edges are found on sRGB-encoded luma, the blend samples the linear input.

#include "srgb.glsl"

layout(location = 0) in vec2 uv;
layout(set = 0, binding = 0) uniform sampler2D colorTex;
layout(push_constant) uniform Metrics { vec4 rtMetrics; }; // 1/w, 1/h, w, h
layout(location = 0) out vec4 outColour;

const float EDGE_THRESHOLD = 0.125;      // of the local maximum luma
const float EDGE_THRESHOLD_MIN = 0.0625; // skip dark regions
const float SUBPIXEL = 0.75;             // strength of single-pixel detail removal
const float STEPS[10] = float[](1.0, 1.0, 1.0, 1.0, 1.5, 2.0, 2.0, 2.0, 4.0, 8.0);

float luma(vec3 linear) {
    return dot(linearToSrgb(linear), vec3(0.299, 0.587, 0.114));
}

float lumaAt(vec2 p) {
    return luma(textureLod(colorTex, p, 0.0).rgb);
}

void main() {
    vec4 center = textureLod(colorTex, uv, 0.0);
    float m = luma(center.rgb);
    float n = luma(textureLodOffset(colorTex, uv, 0.0, ivec2(0, -1)).rgb);
    float s = luma(textureLodOffset(colorTex, uv, 0.0, ivec2(0, 1)).rgb);
    float w = luma(textureLodOffset(colorTex, uv, 0.0, ivec2(-1, 0)).rgb);
    float e = luma(textureLodOffset(colorTex, uv, 0.0, ivec2(1, 0)).rgb);
    float high = max(m, max(max(n, s), max(w, e)));
    float range = high - min(m, min(min(n, s), min(w, e)));
    if (range < max(EDGE_THRESHOLD_MIN, high * EDGE_THRESHOLD)) {
        outColour = center;
        return;
    }

    float nw = luma(textureLodOffset(colorTex, uv, 0.0, ivec2(-1, -1)).rgb);
    float ne = luma(textureLodOffset(colorTex, uv, 0.0, ivec2(1, -1)).rgb);
    float sw = luma(textureLodOffset(colorTex, uv, 0.0, ivec2(-1, 1)).rgb);
    float se = luma(textureLodOffset(colorTex, uv, 0.0, ivec2(1, 1)).rgb);
    bool horizontal = abs(nw + sw - 2.0 * w) + 2.0 * abs(n + s - 2.0 * m) + abs(ne + se - 2.0 * e)
        >= abs(nw + ne - 2.0 * n) + 2.0 * abs(w + e - 2.0 * m) + abs(sw + se - 2.0 * s);

    // the steeper side across the edge
    float before = horizontal ? n : w;
    float after = horizontal ? s : e;
    bool useBefore = abs(before - m) >= abs(after - m);
    float gradient = 0.25 * max(abs(before - m), abs(after - m));
    float edgeLuma = 0.5 * ((useBefore ? before : after) + m);
    vec2 across = horizontal ? vec2(0.0, rtMetrics.y) : vec2(rtMetrics.x, 0.0);
    if (useBefore) across = -across;
    vec2 along = horizontal ? vec2(rtMetrics.x, 0.0) : vec2(0.0, rtMetrics.y);

    // walk both ways to the ends of the edge; the two rows are encoded before averaging
    vec2 p1 = uv, p2 = uv;
    float d1 = 0.0, d2 = 0.0;
    bool done1 = false, done2 = false;
    for (int i = 0; i < STEPS.length() && !(done1 && done2); i++) {
        if (!done1) {
            p1 -= along * STEPS[i];
            d1 = 0.5 * (lumaAt(p1) + lumaAt(p1 + across)) - edgeLuma;
            done1 = abs(d1) >= gradient;
        }
        if (!done2) {
            p2 += along * STEPS[i];
            d2 = 0.5 * (lumaAt(p2) + lumaAt(p2 + across)) - edgeLuma;
            done2 = abs(d2) >= gradient;
        }
    }
    float dist1 = horizontal ? uv.x - p1.x : uv.y - p1.y;
    float dist2 = horizontal ? p2.x - uv.x : p2.y - uv.y;
    // blend only if the nearer end bends away from this pixel's side of the edge
    bool bends = ((dist1 < dist2 ? d1 : d2) < 0.0) != (m < edgeLuma);
    float offset = bends ? 0.5 - min(dist1, dist2) / (dist1 + dist2) : 0.0;

    float average = (2.0 * (n + s + w + e) + nw + ne + sw + se) / 12.0;
    float subpixel = smoothstep(0.0, 1.0, clamp(abs(average - m) / range, 0.0, 1.0));
    offset = max(offset, subpixel * subpixel * SUBPIXEL);

    outColour = vec4(textureLod(colorTex, uv + across * offset, 0.0).rgb, center.a);
}
