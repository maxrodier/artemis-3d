#version 450
#extension GL_GOOGLE_include_directive : require

layout(set = 0, binding = 0) uniform CameraUBO {
    mat4 view;
    mat4 proj;
    vec4 sunDir;
    vec4 sunColor;
    vec4 camPos;
    vec4 fogColor;
    vec4 fogParams;
    // 98 weather zones x 6 vec4, see tools/build_zones.py for layout.
    // Gothic 3 eCWeatherZone_PS volumes: dungeons dim/block sun+ambient,
    // surface regions (authored) retune sun intensity, tint and fog.
    vec4 zones[588];
    vec4 shadow[21];     // cascade matrices, splits, texel sizes, normalized constant/slope biases
    vec4 env[10];        // [0] sky ambient rgb, [1] ground ambient rgb, [2].w sky mode, [7] sun dir, [9] sun radius, sky exposure, fog flag
} ubo;

layout(set = 0, binding = 1) uniform sampler2D tex[4096];
layout(set = 0, binding = 2) uniform sampler2D texDetailA[4096];
layout(set = 0, binding = 3) uniform sampler2D texB[4096];
layout(set = 0, binding = 4) uniform sampler2D texDetailB[4096];
layout(set = 0, binding = 7) uniform sampler2D shadowMap0;
layout(set = 0, binding = 8) uniform sampler2D shadowMap1;
layout(set = 0, binding = 9) uniform sampler2D shadowMap2;
layout(set = 0, binding = 12) uniform sampler2D shadowMap3;

// authored point lights near the camera: header.x = count, then (pos xyz, radius), (rgb, intensity) per light
layout(std430, set = 0, binding = 10) readonly buffer LocalLights {
    vec4 header;
    vec4 data[];
} lights;

layout(set = 0, binding = 11) uniform sampler2D backdropCoverage;
layout(input_attachment_index = 0, set = 0, binding = 13) uniform subpassInput sceneDepth;

#include "shadow_common.glsl"
#include "local_lights.glsl"

#define SKYSTATE_BINDING 5
#define SKYSTATE_FOG
#define SKYVIEW_BINDING 6
#include "skystate.glsl"

layout(push_constant) uniform PushConstants {
    float uTime;
    float uWater;
    float uAlphaTest;
    float uAlphaMode;
    vec4 uUvScales;
    float uGraphMode;
    float uMaterialIndex;
} pc;

layout(location = 0) in vec3 vWorldPos;
layout(location = 1) in vec3 vWorldNorm;
layout(location = 2) in vec2 vUV;
layout(location = 3) in vec4 vColor;
layout(location = 4) flat in float vGrassFade;
layout(location = 5) flat in float vFade;
layout(location = 6) flat in vec3 vInstanceTint;
layout(location = 7) flat in vec3 vBackdropClip;

layout(location = 0) out vec4 outColor;

void main() {
    int graphMode = int(pc.uGraphMode + 0.5);
    int materialIndex = int(pc.uMaterialIndex + 0.5);
    if ((graphMode & 512) != 0) {
        float handoffDistance = max(ubo.fogParams.y, 1.0);
        bool covered;
        if ((graphMode & 2048) != 0) {
            // Low-poly proxy objects still use the broad resident-detail square:
            // unlike terrain cells, individual props do not provide exact footprint coverage.
            float clipHalfExtent = vBackdropClip.z + 0.05;
            covered = abs(vWorldPos.x - vBackdropClip.x) <= clipHalfExtent
                && abs(vWorldPos.y - vBackdropClip.y) <= clipHalfExtent;
        } else {
            // Low-poly terrain is suppressed only in 100 m sectors that actually
            // contributed a resident high-detail landscape cell. The binary mask is
            // indexed by global world cell, with cell 0 centred in texel 64.
            vec2 cell = floor(vWorldPos.xy / 100.0);
            vec2 coverageUv = (cell + vec2(64.5)) / 128.0;
            covered = all(greaterThanEqual(coverageUv, vec2(0.0)))
                && all(lessThan(coverageUv, vec2(1.0)))
                && textureLod(backdropCoverage, coverageUv, 0.0).r > 0.5;
        }
        if (covered && length(vWorldPos - ubo.camPos.xyz) <= handoffDistance) discard;
    }
    vec3 n = normalize(vWorldNorm);
    // Gothic's vertex normals are authored surface normals. The original meshes use
    // the opposite winding convention from this Vulkan pipeline, so gl_FrontFacing is
    // not a reliable indicator of the visible surface orientation after mirroring.
    // Adanos world.hlsl lights painted vegetation mostly like the ground it
    // grows from; thin two-sided cards otherwise go black on their unlit side.
    if ((graphMode & 32) != 0) n = normalize(mix(n, vec3(0.0, 0.0, 1.0), 0.75));
    vec3 l = normalize(ubo.sunDir.xyz);

    // ---- per-fragment weather zone blending ----
    // zones overwrite sun/ambient/fog inside their volume with smooth falloff;
    // overlapping zones are weight-normalized, remaining weight = global default
    float accSunScale = 0.0, accAmbScale = 0.0, wsum = 0.0;
    vec3 accSunTint = vec3(0.0);
    float accFs = 0.0, accFe = 0.0, fogW = 0.0;
    vec3 accFog = vec3(0.0);
    for (int i = 0; i < 98; i++) {
        if (i >= 96 && skyIsAtmosphere()) continue; // authored surface zones are superseded by the atmosphere sky (Adanos has no such zones)
        vec4 z0 = ubo.zones[i * 6];
        vec4 z1 = ubo.zones[i * 6 + 1];
        vec3 rel = vWorldPos - z0.xyz;
        float w;
        if (z0.w < 0.5) {
            // sphere: z1.x = inner radius, z1.y = outer radius
            float d = length(rel);
            w = 1.0 - smoothstep(z1.x, z1.y, d);
        } else {
            // box: z1.xyz inner half-extends, z2 outer half-extends (axis-aligned approx)
            vec4 z2 = ubo.zones[i * 6 + 2];
            vec3 t = (abs(rel) - z1.xyz) / max(z2.xyz - z1.xyz, vec3(0.001));
            w = 1.0 - clamp(max(t.x, max(t.y, t.z)), 0.0, 1.0);
        }
        if (w > 0.001) {
            vec4 z3 = ubo.zones[i * 6 + 3];
            vec4 z4 = ubo.zones[i * 6 + 4];
            accSunTint += z3.rgb * w;
            accSunScale += z3.w * w;
            accAmbScale += z4.x * w;
            if (z4.w > 0.5 && (i < 96 || !adanosFogOn())) { // authored surface zones' fog is superseded by the Adanos fog model
                vec4 z5 = ubo.zones[i * 6 + 5];
                vec3 zoneFog = z5.rgb;
                if (i >= 96) zoneFog *= clamp(ubo.env[7].w, 0.0, 1.0);
                accFog += zoneFog * w;
                accFs += z4.y * w;
                accFe += z4.z * w;
                fogW += w;
            }
            wsum += w;
        }
    }
    float zw = min(wsum, 1.0);
    float sunScale = 1.0, ambScaleZ = 1.0;
    vec3 sunTint = vec3(1.0);
    vec3 fogCol = ubo.fogColor.rgb;
    if (skyIsAtmosphere() && ubo.env[9].z > 0.5) fogCol = atmoFogColor(vWorldPos);
    float fogStart = ubo.fogParams.x, fogEnd = ubo.fogParams.y;
    if (wsum > 0.001) {
        sunTint = mix(vec3(1.0), accSunTint / wsum, zw);
        sunScale = mix(1.0, accSunScale / wsum, zw);
        ambScaleZ = mix(1.0, accAmbScale / wsum, zw);
        if (fogW > 0.001) {
            fogCol = mix(fogCol, accFog / fogW, zw);
            fogStart *= mix(1.0, accFs / fogW, zw);
            fogEnd *= mix(1.0, accFe / fogW, zw);
        }
    }
    vec3 zoneSun = skySunLight(ubo.sunColor.rgb) * sunTint * sunScale;

    float ndl = max(dot(n, l), 0.0);
    float hemi = clamp(n.z * 0.5 + 0.5, 0.0, 1.0);
    vec3 skyAmb = skyAmbientHigh(ubo.env[0].rgb);
    vec3 gndAmb = skyAmbientLow(ubo.env[1].rgb);
    vec3 amb = mix(gndAmb, skyAmb, hemi) * 0.95 * ambScaleZ * (skyIsAtmosphere() ? ubo.env[8].w : 1.0);

    vec4 texel;
    if (pc.uWater > 1.5) {
        if (pc.uWater > 2.5) {
        // tree impostor card: blend the two adjacent baked horizontal views (premultiplied alpha)
        float vi = vColor.x;
        float f0 = floor(vi);
        float ft = vi - f0;
        float f1 = mod(f0 + 1.0, 8.0);
        float cu = clamp(vUV.x, 0.004, 0.996);
        vec4 ca = texture(tex[materialIndex], vec2((f0 + cu) / 8.0, vUV.y));
        vec4 cb = texture(tex[materialIndex], vec2((f1 + cu) / 8.0, vUV.y));
        float al = mix(ca.a, cb.a, ft);
        texel = vec4((ca.rgb * ca.a * (1.0 - ft) + cb.rgb * cb.a * ft) / max(al, 1e-4), al);
        } else {
        // pick the baked octahedral frame for the local view direction (ImpostorBaker layout)
        vec3 dl = normalize(vColor.xyz);
        vec3 abc = vec3(dl.x, dl.z, dl.y);
        vec2 p = abc.xy / (abs(abc.x) + abs(abc.y) + abs(abc.z));
        if (abc.z < 0.0) p = (1.0 - abs(p.yx)) * vec2(p.x >= 0.0 ? 1.0 : -1.0, p.y >= 0.0 ? 1.0 : -1.0);
        vec2 f = floor((p * 0.5 + 0.5) * 7.0 + 0.5);
        texel = texture(tex[materialIndex], (f + vUV) / 8.0);
        }
    } else {
        vec4 colorA = texture(tex[materialIndex], vUV * pc.uUvScales.x);
        if ((graphMode & 2) != 0) colorA *= texture(texDetailA[materialIndex], vUV * pc.uUvScales.y);
        if ((graphMode & 1) != 0) {
            vec4 colorB = texture(texB[materialIndex], vUV * pc.uUvScales.z);
            if ((graphMode & 4) != 0) colorB *= texture(texDetailB[materialIndex], vUV * pc.uUvScales.w);
            texel = mix(colorA, colorB, clamp(vColor.r, 0.0, 1.0));
        } else {
            texel = colorA;
        }
    }
    // masked materials alpha-test against their per-material reference value
    // (eEShaderMaterialBlendMode_Masked in the original .xshmat data); for all
    // other materials the texture alpha is a spec/gloss mask, not coverage
    if ((graphMode & 32) != 0) texel.rgb *= vInstanceTint;
    if ((graphMode & 32) != 0) {
        // Adanos dissolves grass with the same 4x4 ordered clip used for LOD
        // fades. The vertex stage supplies one fade value for the whole plant.
        float grassVisibility = vGrassFade;
        if (grassVisibility <= 0.0) discard;
        ivec2 bp = ivec2(gl_FragCoord.xy) & 3;
        int bayerIndex = bp.y * 4 + bp.x;
        int bayer[16] = int[16](0,8,2,10,12,4,14,6,3,11,1,9,15,7,13,5);
        float threshold = (float(bayer[bayerIndex]) + 0.5) / 16.0;
        if (threshold >= grassVisibility) discard;
    }
    if (vFade != 0.0) {
        // Adanos LOD crossfade: screen-door 4x4 Bayer, incoming keeps threshold < progress,
        // outgoing keeps the complementary pixels.
        float fp = abs(vFade) - 1.0;
        ivec2 fbp = ivec2(gl_FragCoord.xy) & 3;
        int fbayer[16] = int[16](0,8,2,10,12,4,14,6,3,11,1,9,15,7,13,5);
        float fthr = (float(fbayer[fbp.y * 4 + fbp.x]) + 0.5) / 16.0;
        if (vFade > 0.0 ? fthr >= fp : fthr < fp) discard;
    }
    if (pc.uAlphaTest > 0.0 && texel.a <= pc.uAlphaTest) discard;

    // water: G3 renders it shader-driven (ge_river/ge_ocean.fx).
    // approximation of the original pipeline without reflection/refraction passes:
    // three scrolled normal-map layers, Schlick fresnel mixing the water body against a
    // rippled sky reflection, absorption by the depth of the water column, shore foam
    // and a sun specular glint.
    if (pc.uWater > 0.5 && pc.uWater < 1.5) {
        // Match the original's open-sea cascade structure approximately: broad,
        // medium and fine ripple layers. A minimum mip smooths the two broad
        // layers nearby; far away they stay one level sharper than ordinary
        // mipmapping, which would flatten the sea, without sparkling.
        // Mapped by world position at the sea meshes' authored scale: the low-poly
        // backdrop tiles carry no UVs and overlap the detailed meshes, so every layer
        // must produce the same surface.
        vec2 wpos = vWorldPos.xy * 0.1;
        vec2 uv0 = wpos * 0.04 + vec2(pc.uTime * 0.004, pc.uTime * 0.003);
        vec2 uv1 = wpos * 0.27 + vec2(pc.uTime * 0.023, pc.uTime * 0.017);
        vec4 s0 = textureLod(tex[materialIndex], uv0, max(1.5, textureQueryLod(tex[materialIndex], uv0).y - 1.0));
        vec4 s1 = textureLod(tex[materialIndex], uv1, max(1.0, textureQueryLod(tex[materialIndex], uv1).y - 1.0));
        vec4 s2 = texture(texDetailA[materialIndex], wpos - vec2(pc.uTime * 0.019, pc.uTime * 0.029));
        vec2 xy0 = vec2(s0.a, s0.g) * 2.0 - 1.0;
        vec2 xy1 = vec2(s1.a, s1.g) * 2.0 - 1.0;
        vec2 xy2 = vec2(s2.a, s2.g) * 2.0 - 1.0;
        vec2 rippleXY = xy0 * 0.45 + xy1 * 0.75 + xy2 * 0.55;
        vec3 wn = normalize(vec3(rippleXY * 1.15, 1.35)); // mostly-up, z-up world
        vec3 toWater = vWorldPos - ubo.camPos.xyz;
        float wdist = length(toWater);
        vec3 viewDir = -toWater / wdist;
        // water column from the opaque scene behind the surface (infinite reversed-Z, 0 = nothing)
        float bedDepth = subpassLoad(sceneDepth).r;
        float viewZ = -(ubo.view * vec4(vWorldPos, 1.0)).z;
        float stretch = bedDepth > 0.0 ? max(ubo.proj[3][2] / bedDepth / viewZ - 1.0, 0.0) : 1e4;
        float pathLength = wdist * stretch;             // along the view ray
        float columnDepth = abs(toWater.z) * stretch;   // vertical
        float absorbed = 1.0 - exp(-(0.08 * pathLength + 0.3 * columnDepth));
        float deepness = 1.0 - exp(-columnDepth / 4.0);
        float dayK = 0.04 + 0.96 * clamp(ubo.env[7].w, 0.0, 1.0);
        float wShadow = sunShadow(vWorldPos, wn);
        vec3 wLocal = localLightDiffuse(vWorldPos, wn);
        vec3 body = mix(vec3(0.018, 0.060, 0.070), vec3(0.025, 0.075, 0.100), deepness) * dayK
            + mix(vec3(0.010, 0.028, 0.030), vec3(0.008, 0.024, 0.030), deepness)
                * (amb * 0.5 + zoneSun * 0.03 * wShadow + wLocal * 0.5);
        vec3 reflectedSky = skyIsAtmosphere()
            ? atmosphereRadiance(reflect(-viewDir, wn))
            : mix(gndAmb, skyAmb, 0.9);
        vec3 skyRefl = reflectedSky * mix(0.58, 0.28, deepness);
        float fres = (0.03 + 0.97 * pow(1.0 - max(dot(viewDir, wn), 0.0), 5.0)) * mix(1.0, 0.65, deepness);
        vec3 h = normalize(viewDir + l);
        vec3 glint = zoneSun * wShadow * pow(max(dot(wn, h), 0.0), 180.0) * 1.6;
        // blended over the bed: reflection + transmitted share of the body, the rest shows the bed
        float waterAlpha = fres + absorbed * (1.0 - fres);
        vec3 premultiplied = fres * skyRefl + (1.0 - fres) * absorbed * body + glint;
        // broken foam line in the shallowest water, faded out before it can alias
        float foam = (1.0 - smoothstep(0.05, 0.5, columnDepth)) * smoothstep(-0.1, 0.5, xy1.x + xy2.y)
            * (1.0 - smoothstep(60.0, 200.0, wdist)) * 0.6;
        vec3 foamColor = 0.5 * (amb + zoneSun * wShadow * max(dot(wn, l), 0.0) + wLocal);
        premultiplied = mix(premultiplied, foamColor, foam);
        waterAlpha = mix(waterAlpha, 1.0, foam);
        vec3 wcol = premultiplied / max(waterAlpha, 1e-4);
        waterAlpha *= smoothstep(0.0, 0.12, columnDepth); // soft shoreline
        float wf = clamp((wdist - fogStart) / max(fogEnd - fogStart, 1.0), 0.0, 1.0);
        float wfog = wf * wf * 0.6 + wf * 0.4;
        if (adanosFogOn()) wfog = mix(adanosFogAmount(vWorldPos), wfog, fogW > 0.001 ? zw : 0.0);
        wcol = mix(wcol, fogCol, wfog);
        outColor = vec4(wcol * cascadeTint(vWorldPos), waterAlpha);
        return;
    }

    vec3 base = texel.rgb;
    // Adanos world.hlsl: vertex diffuse alpha shades ambient as lerp(.65,1,shade).
    float shade = clamp(vColor.r, 0.0, 1.0);
    float baked = mix(0.65, 1.0, shade);
    float sunVisibility = sunShadow(vWorldPos, n);
    vec3 localDiffuse = localLightDiffuse(vWorldPos, n);
    vec3 col = base * (amb * baked + zoneSun * ndl * sunVisibility + localDiffuse);
    float fallAlpha = -1.0;
    if ((graphMode & 256) != 0) {
        // waterfall (G3 blend mode 7 'brighten'): flowing white veil, thicker towards the sheet's centre line
        // The waterfall diffuse texture carries almost no shape in RGB; its
        // original opacity role uses the alpha channel as the foam/streak field.
        vec4 s0 = texture(tex[materialIndex], vec2(vUV.x, vUV.y - pc.uTime * 0.42));
        vec4 s1 = texture(tex[materialIndex], vec2(vUV.x * 1.13 + 0.31, vUV.y * 1.31 - pc.uTime * 0.73));
        float foam = s0.a * 0.68 + s1.a * 0.52;
        float streak = clamp((foam - 0.34) * 1.9, 0.0, 1.0);
        col = vec3(0.88, 0.94, 1.0) * (amb * 0.55 + zoneSun * 0.18 * sunVisibility + localDiffuse * 0.5 + vec3(0.055));
        fallAlpha = clamp(streak * 0.58, 0.0, 0.68);
    }

    float dist = length(vWorldPos - ubo.camPos.xyz);
    float f = clamp((dist - fogStart) / max(fogEnd - fogStart, 1.0), 0.0, 1.0);
    float fogAmount = f * f * 0.6 + f * 0.4;
    if (adanosFogOn()) fogAmount = mix(adanosFogAmount(vWorldPos), fogAmount, fogW > 0.001 ? zw : 0.0);
    col = mix(col, fogCol, fogAmount);

    // alpha-blend materials (spiderwebs, hair, flags...) output coverage alpha;
    // opaque materials write 1.0 which makes blending a no-op for them
    outColor = vec4(col * cascadeTint(vWorldPos), fallAlpha >= 0.0 ? fallAlpha : (pc.uAlphaMode > 0.5 ? texel.a : 1.0));
}
