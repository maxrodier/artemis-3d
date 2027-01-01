# Painted vegetation rendering plan

## Problem statement

Painted small vegetation — grass, herbs, ferns, bushes, and underbrush stored in `eCVegetation_PS` property sets — currently looks materially different from the original game. In close-up captures it reads as repetitive dark-green ribbons or flat mats draped over terrain and rocks instead of varied, planted tufts with volume.

This document is about the painted vegetation system only. SpeedTree trunks, branches, leaf cards, and tree impostors are separate systems and are out of scope except where they share shader or transform infrastructure.

## Current evidence

Facts established from the original data and the current renderer:

- Painted vegetation is not ordinary entity placement. Archetype geometry is embedded in `eCVegetation_Mesh`; placements are embedded in `eCVegetation_Grid`.
- Placement records contain mesh type/index, position, rotation quaternion, width/height scales, and a per-instance baked color.
- The quaternion order is effectively `x,y,z,w`. Interpreting it as `w,x,y,z` would invert plants; the current order is therefore not the primary bug.
- The scale interpretation matches g3dit: horizontal X/Z use `scaleWidth`, vertical Y uses `scaleHeight`.
- Some apparent carpet density is authored. Several archetypes are already multi-plant patches several metres wide, not individual plants.
- Alpha cutout is at least partly working; the artifacts are not simply opaque rectangles.
- Archetype UVs often lie outside `[0,1]` and include negative coordinates. Correct atlas sampling therefore depends on the exact combination of texture wrapping/mirroring and shader V-flip.
- The original Adanos grass path is a special instanced pipeline. It uses per-instance color, grass-specific fade, wind bending, and body/push deformation. Artemis currently treats painted vegetation largely as ordinary rigid static geometry.
- Artemis currently ignores the placement color, so large areas use identical neutral tinting and lose authored hue/brightness variation.
- The current vegetation transform uses the generic `G3Transforms.instanceMatrix` path. That path is validated for ordinary entities, but painted vegetation has not been independently validated and may not share the same mesh-basis/mirroring convention.
- The shader's grass normal adjustment — blending vegetation normals mostly toward the ground/up normal — is broadly consistent with the original lighting model and should not be assumed wrong.

## Diagnosis

The most likely explanation is not one single export bug. The current image is consistent with correct raw vegetation geometry being rendered through an incomplete generic static-mesh path:

1. the vegetation instance transform may use the wrong basis/mirror conversion;
2. negative/out-of-range atlas UVs may not be sampled with original wrap/flip semantics;
3. per-instance placement color is missing;
4. grass-specific shading, fading, thinning, and wind/flexibility semantics are missing;
5. the authored wide multi-plant patches make these errors especially visible.

The transform and UV issues are the two correctness-critical unknowns. The missing tint is confirmed. Missing wind is real but mostly affects motion rather than the static silhouette.

## Goals

- Render painted vegetation as vegetation, not as generic opaque static props.
- Match original placement orientation, scale, atlas-region selection, tint, alpha cutout, and lighting response.
- Preserve performance despite the very high placement count.
- Keep the system asset-free in the repository: validation may use local original data and local captures, but no proprietary or derived assets are committed.

## Non-goals

- SpeedTree geometry generation or tree-card impostors.
- A general forward/deferred renderer redesign.
- Implementing the complete original vegetation system in one step.
- Committing oracle images, extracted textures, meshes, or other Gothic 3 derived data.

## Proposed solution

### Phase 0 — make the system measurable

Add temporary diagnostics before changing visuals:

- Dump a few representative placements with mesh type/index, archetype texture, position, quaternion, scales, color, archetype bounds, UV range, and resulting render matrix.
- Add a debug view or shader mode for:
  - vegetation mesh id/type;
  - raw UV coordinates visualized as `fract(uv)`;
  - sampled albedo before lighting;
  - per-instance tint;
  - vegetation normals.
- Export or render isolated test scenes containing one archetype/placement at a time.
- Use the existing debug framebuffer capture path for repeatable close-up captures.

Deliverable: a short evidence table saying whether transform, UV addressing, tint, or shading explains each visible defect.

### Phase 1 — validate and fix the vegetation transform

Create a dedicated vegetation transform path instead of silently reusing the generic entity conversion.

- Compare the current `instanceMatrix` result with g3dit's interpretation and, where possible, an original close-up capture.
- Determine whether painted vegetation meshes use the same mirror convention as ordinary static meshes or the simpler baked/world-space convention.
- Encode the correct conversion in a clearly named function such as `G3Transforms.vegetationMatrix`.
- Unit-test it with fixed synthetic quaternions and scale values:
  - identity rotation remains upright;
  - yaw rotation rotates around the correct world axis;
  - width scaling affects horizontal X/Z equally;
  - height scaling affects vertical Y only;
  - mirrored behavior is explicit and intentional.
- Keep placements spatially grouped, but do not bake away information needed for later tint/fade/wind work.

Validation: isolated archetypes must stand upright, rotate around their base, and not appear smeared or draped in directions inconsistent with the original data.

### Phase 2 — validate and fix atlas UV semantics

Do not clamp or “repair” negative/out-of-range UVs. They are meaningful atlas coordinates.

- Determine the original effective sampler behavior for vegetation diffuse textures.
- Test the exact matrix of current choices:
  - repeat versus mirrored-repeat;
  - raw texture V versus shader-flipped V;
  - negative coordinate behavior.
- If DirectX-style integer mirroring differs from Vulkan `MIRRORED_REPEAT` at exact integer boundaries, implement the required wrapping behavior explicitly or select the correct sampler mode.
- Keep UV correction centralized in the vegetation vertex/material path rather than adding ad-hoc per-texture hacks.

Validation: each inspected archetype must select the intended herb/fern/bush sprite from the composite atlas, verified against the extracted atlas locally without committing it.

### Phase 3 — implement per-instance placement tint

This is already confirmed original behavior.

- Preserve `colorARGB` through scanning/loading instead of discarding it.
- Validate byte order with unit tests. The file stores little-endian BGRA bytes, which the Java integer representation interprets as `AARRGGBB`; validate red/green/blue extraction explicitly rather than relying on the field name alone.
- Multiply vegetation diffuse albedo by the instance tint in the fragment stage, matching the original grass material rule.
- Prefer a side-band per-instance color stream or a deliberate instance-layout extension. Do not overload spare matrix bottom-row elements without auditing existing LOD/fade metadata uses.
- Alpha from the placement color should not affect coverage unless original evidence proves otherwise; the original visual use is RGB tint.

Validation: repeated instances of the same archetype must show the authored variation while preserving texture detail and alpha silhouettes.

### Phase 4 — formalize grass material semantics

Make painted vegetation a distinct material/render category rather than relying on pseudo-material conventions alone.

Required semantics:

- masked alpha-tested coverage using the authored reference value;
- two-sided rasterization/no backface culling for vegetation cards;
- authored geometric normals retained for silhouette/orientation, then blended mostly toward ground/up for lighting as in the original;
- no backface normal inversion for grass cards unless oracle evidence requires it;
- grass distance fade measured from the plant origin;
- thin-foliage GI metadata remains correct.

Do not fold vegetation into tree-card flags 64/128. Those bits encode SpeedTree behavior and are unrelated even where the numeric flag names look similar.

Validation: vegetation lighting should resemble the ground it grows from without losing all shape; there should be no rectangular halos, black card backs, or hard GI occlusion walls.

### Phase 5 — implement grass density/fade behavior accurately

After correctness is stable:

- Confirm the original vegetation tier's fade start/end and thinning rules.
- Keep continuous alpha/dither fade if it matches the oracle better than popping.
- Implement deterministic even/odd thinning only if needed for lower tiers or performance.
- Measure CPU classification cost and GPU frame time before optimizing. Do not remove authored density merely because it looks unfamiliar.

Validation: no visible popping at close/mid range, no holes in meadows, and no large frame-time regression.

### Phase 6 — wind and flexibility

Implement motion only after static correctness passes.

- Recover or synthesize per-vertex flexibility. If the embedded archetype does not contain a direct stream, use a documented approximation such as height-normalized flexibility, then validate visually.
- Implement the original-style grass bend:
  - bend about the plant base;
  - horizontal displacement increases with height/flexibility;
  - vertical drop preserves approximate blade length.
- Add body/push deformation only as a later separate feature.

Validation: static frame shape must remain correct with wind disabled; moving vegetation must not rotate whole patches as rigid cards.

### Phase 7 — performance hardening

Only after semantic correctness:

- Batch by archetype/material and preserve spatial-cell culling.
- Keep per-frame instance streams compact; measure whether tint fits best in an expanded stride, side-band stream, or storage buffer.
- Consider GPU culling/compaction only if CPU classification remains a measured bottleneck.
- Do not trade correctness for instancing optimizations; the original look is the acceptance target.

## Validation plan

For every phase:

1. Run `mvn test`.
2. Run validation-enabled smoke and resize checks; expected validation-line count is zero.
3. Capture the same Faring close-up camera before and after the change through the debug server.
4. Compare fixed-route captures against:
   - the immediately previous Artemis build, to isolate regressions;
   - local Adanos/oracle references, to measure progress.
5. Inspect close-up grass/fern/bush views manually for:
   - upright planted orientation;
   - correct sprite/atlas selection;
   - per-instance color variation;
   - no rectangular card artifacts;
   - no vegetation growing sideways across rocks unless authored placement does so;
   - no new holes or distance popping.
6. Record representative GPU timings, especially G-buffer and forward-pass cost.

## Acceptance criteria

The work is complete when:

- representative Faring and oracle-route vegetation close-ups show correct orientation, scale, atlas sprites, and color variation;
- static captures no longer read as uniform dark-green carpeting caused by renderer semantics;
- vegetation-specific behavior is explicit in code rather than scattered across generic static-mesh hacks;
- validation-enabled runs are clean;
- performance is no worse than the current implementation by a significant margin;
- no proprietary validation assets or captures are committed.

## Open questions

- Does painted vegetation use the same mirror/basis convention as ordinary static entities, or a separate baked convention?
- Exactly which sampler addressing mode did the original vegetation shader use, especially for negative UVs?
- Is per-vertex flexibility recoverable from original archetype/material data, or must it be synthesized?
- What are the exact default/high-tier grass fade distances and thinning rules in the original configuration?
- Should vegetation instance color be carried in expanded instance vertices, a parallel vertex stream, or a small storage buffer once LOD metadata is accounted for?
