#version 450

layout(location = 0) in vec2 vUV;
layout(location = 1) in float vAlpha;
layout(location = 2) in vec3 vTint;
layout(location = 3) in float vMode;

layout(location = 0) out vec4 outColor;

void main() {
    float mask = vMode > 0.5 ? 1.0 - smoothstep(0.55, 1.0, length(vUV)) : 1.0 - abs(vUV.x);
    outColor = vec4(vTint, vAlpha * mask);
}
