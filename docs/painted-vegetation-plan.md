# Painted vegetation rendering plan

## Problem statement

Painted small vegetation — grass, herbs, ferns, bushes, and underbrush stored in `eCVegetation_PS` property sets — originally looked materially different from the original game in Artemis. In close-up captures it read as repetitive dark-green ribbons or flat mats draped over terrain and rocks instead of varied, planted tufts with volume.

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
- The original Adanos grass path is a special instanced pipeline. It uses per-instance color, grass-specific fade, wind bending, and body/push deformation. Artemis still treats painted vegetation largely as rigid static geometry, although the first recovery pass now carries vegetation-specific UV, tint, and fade semantics through that path.
- Before this recovery work, Artemis ignored the placement color, so large areas used identical neutral tinting and lost authored hue/brightness variation.
- Static `.xcmsh` meshes use `G3Transforms.worldBakedMatrix` and render correctly. Before this recovery work, painted vegetation used `G3Transforms.instanceMatrix`, whose extra local-Z mirror correction made vegetation mirrored relative to the static-prop convention. Trees still use `instanceMatrix`; vegetation is now split out without changing tree behavior.
- The shader's grass normal adjustment — blending vegetation normals mostly toward the ground/up normal — is broadly consistent with the original lighting model and should not be assumed wrong.

## Implementation status after the first recovery pass

The first implementation pass is complete and the main static-shape bug is resolved:

- **UV semantics solved.** The embedded archetypes keep their authored V coordinate; because xcmsh UVs are pre-flipped during upload and flipped back in the shader, vegetation must bypass that second shader flip. The shared world sampler must use ordinary repeat, matching Adanos' `linearWrap` sampler. The decisive evidence is archetype identity recovered from the embedded `MeshFilePath` property: mesh 5 is `G3_Brush_Plant_Crops_01.xcmsh`. Repeat plus raw V selects the wheat/crop sprite from the herb atlas, while the old mirror plus flipped-V path selected unrelated leaves/dirt and produced the rectangular pale mat artifacts.
- **Transform basis solved.** The embedded vegetation vertex, UV, and index streams are byte-identical to the corresponding source `.xcmsh` streams (tested explicitly for the crops archetype). Painted vegetation therefore uses the same validated `worldBakedMatrix` family as static xcmsh/landscape geometry. The legacy `instanceMatrix` A/B diagnostic was removed after validation.
- **Placement tint is implemented.** The serialized little-endian BGRA payload is read as ARGB integer bits (red bits 16-23, green 8-15, blue 0-7). A unit test pins the byte order using the first original placement. RGB tint is transported in the three affine bottom-row matrix slots and restored to zero in both color and shadow vertex shaders. This packing was chosen because painted grass has no LOD crossfade metadata; it must be revisited if vegetation ever uses those slots.
- **Grass shadow fade is aligned with the color pass.** Both passes use the same ordered 4x4 visibility test, so grass does not continue casting full shadows after its visible pixels dissolve.
- **Validation result:** the fixed Faring close-up changed from flat ribbons/rectangular pale mats into upright grass and wheat/crop clumps. Validation-enabled smoke, resize, and 1080p route captures are clean (`validation_lines=0`). `G3PakTests` passes 99/99, including the crop mesh-name and tint byte-order checks.

Review follow-up evidence:

- Adanos `world.hlsl` uses `linearWrap` in its default world diffuse-material evaluation and explicitly uses the same sampler for grass and tree impostor diffuse sampling. The repeat-addressing change is therefore not merely a vegetation-specific hypothesis; it is the oracle baseline for ordinary wrap-based world materials. Material-specific sampler exceptions can still exist, but evidence must be per material before adding another global mode.
- The same oracle shader defines `GrassInstance { world, norm, color }`. This confirms two implementation directions: vegetation has a separate normal transform under non-uniform scale, and the matrix bottom-row tint packing is only a temporary substitute for a dedicated per-instance stream.
- `world.vert` now uses the inverse-transpose equivalent for rotation/axis-scale affine instance matrices when transforming normals. Plain `mat3(instance)` remains correct only for uniform scale and is not the vegetation rule.
- An exact-pose Adanos close-up capture of the Faring vegetation hillside has been compared with the fixed Artemis view. The comparison supports retaining direct byte/255 tint multiplication for now: Adanos renders scene-linear HDR, the shader multiplies the sampled diffuse by the float instance color without an in-shader gamma conversion, and the current Artemis vegetation is already generally darker than the oracle because of missing GI/water/background lighting. There is no visual evidence for an additional `pow(tint, 2.2)` darkening at this time.

Representative local captures (not committed):

```text
target/debug-captures/faring-veg-world-repeat-rawuv-tint.png     # corrected
target/debug-captures/faring-veg-instance-repeat-rawuv-tint.png  # transform A/B
target/debug-captures/faring-veg-world-mirror-tint.png           # old wrong UV matrix
target/debug-captures/faring-veg-world-repeat-tint.png           # repeat + wrong V flip
```

## Original diagnosis

The original image was not explained by one single export bug. It was consistent with correct raw vegetation geometry being rendered through an incomplete generic static-mesh path:

1. the vegetation instance transform used the entity-local mirror conversion rather than the validated static/world-baked convention;
2. negative/out-of-range atlas UVs were sampled with the wrong wrap/V-flip combination;
3. per-instance placement color was missing;
4. grass-specific shading, fading, thinning, and wind/flexibility semantics were missing;
5. the authored wide multi-plant patches made these errors especially visible.

The first recovery pass confirms that the UV matrix was the dominant visible bug. The missing tint and transform inconsistency were also real. Missing wind is real but mostly affects motion rather than the static silhouette.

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

Status: partially complete. Mesh identity, UV ranges, tint values, matrix conventions, and fixed-camera captures were sufficient for the first pass; a reusable isolated-archetype scene remains useful.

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

Status: complete. Embedded streams are exact raw xcmsh data, so the validated static xcmsh world-baked basis applies.

Create a dedicated vegetation transform path instead of silently reusing the generic entity conversion.

- Test the world-baked/static-mesh convention first: it is the leading hypothesis because painted vegetation is also local-space archetype geometry and correctly rendered static meshes no longer use the entity-local mirror correction.
- Render isolated archetypes with the current `instanceMatrix` conversion and the world-baked conversion as an A/B debug switch.
- Compare both variants with g3dit's interpretation and, where possible, an original close-up capture.
- Encode the winning conversion in a clearly named function such as `G3Transforms.vegetationMatrix`; do not change the tree placement path, which still uses `instanceMatrix`.
- Unit-test it with fixed synthetic quaternions and scale values:
  - identity rotation remains upright;
  - yaw rotation rotates around the correct world axis;
  - width scaling affects horizontal X/Z equally;
  - height scaling affects vertical Y only;
  - mirrored behavior is explicit and intentional.
- Keep placements spatially grouped, but do not bake away information needed for later tint/fade/wind work.

Validation: isolated archetypes must stand upright, rotate around their base, and not appear smeared or draped in directions inconsistent with the original data.

### Phase 2 — validate and fix atlas UV semantics

Status: complete for the dominant herb composite atlas path. Repeat addressing plus authored vegetation V is now the default.

Do not clamp or “repair” negative/out-of-range UVs. They are meaningful atlas coordinates.

- Audit the original effective sampler behavior for all world materials, not only vegetation: Artemis previously used `MIRRORED_REPEAT` for the shared world sampler, so a repeat-versus-mirror mistake would also affect terrain and props with out-of-range UVs.
- Test the exact matrix of current choices:
  - repeat versus mirrored-repeat;
  - raw texture V versus shader-flipped V;
  - negative coordinate behavior.
- Vulkan `MIRRORED_REPEAT` matches Direct3D mirror mode at integer boundaries, so no special integer-boundary emulation is needed.
- If the original behavior is ordinary repeat, fix the shared world sampler globally after capture validation. Use a vegetation-specific override only if evidence shows vegetation was an exception.

Validation: each inspected archetype must select the intended herb/fern/bush sprite from the composite atlas, verified against the extracted atlas locally without committing it.

### Phase 3 — implement per-instance placement tint

Status: implemented and byte-order-tested.

This is already confirmed original behavior.

- Preserve `colorARGB` through scanning/loading instead of discarding it.
- Validate byte order with unit tests. The file stores little-endian BGRA bytes, which the Java integer representation interprets as `AARRGGBB`; validate red/green/blue extraction explicitly rather than relying on the field name alone.
- Multiply vegetation diffuse albedo by the instance tint in the fragment stage, matching the original grass material rule.
- Prefer a side-band per-instance color stream or a deliberate instance-layout extension. Do not overload spare matrix bottom-row elements without auditing existing LOD/fade metadata uses.
- Alpha from the placement color should not affect coverage unless original evidence proves otherwise; the original visual use is RGB tint.

Validation: repeated instances of the same archetype must show the authored variation while preserving texture detail and alpha silhouettes.

### Phase 4 — formalize grass material semantics

Status: partially complete. Vegetation is flag 32 with raw-V/tint/fade handling; full original shading semantics and Batch-D integration remain open.

Make painted vegetation a distinct material/render category rather than relying on pseudo-material conventions alone.

Required semantics:

- masked alpha-tested coverage using the authored reference value;
- two-sided rasterization/no backface culling for vegetation cards;
- authored geometric normals retained for silhouette/orientation, then blended mostly toward ground/up for lighting as in the original;
- no `gl_FrontFacing` normal inversion for grass cards: this is a deliberate vegetation exception to the Batch-D two-sided-surface normal rule because the original grass path keeps authored normals, even though ordinary two-sided surfaces may flip backface normals;
- grass distance fade measured from the plant origin;
- thin-foliage GI metadata remains correct.

Do not fold vegetation into tree-card flags 64/128. Those bits encode SpeedTree behavior and are unrelated even where the numeric flag names look similar.

Validation: vegetation lighting should resemble the ground it grows from without losing all shape; there should be no rectangular halos, black card backs, or hard GI occlusion walls.

### Phase 5 — implement grass density/fade behavior accurately

Status: first continuous ordered fade implemented; exact tier distances/thinning remain open.

After correctness is stable:

- Confirm the original vegetation tier's fade start/end and thinning rules.
- Keep continuous alpha/dither fade if it matches the oracle better than popping.
- Implement deterministic even/odd thinning only if needed for lower tiers or performance.
- Measure CPU classification cost and GPU frame time before optimizing. Do not remove authored density merely because it looks unfamiliar.

Validation: no visible popping at close/mid range, no holes in meadows, and no large frame-time regression.

### Phase 6 — grass shadow behavior

Status: first implementation complete; cascade participation and oracle comparison remain open.

Define shadow behavior explicitly instead of inheriting it accidentally.

- Determine from the oracle whether painted grass casts shadows and whether participation changes by cascade or vegetation tier.
- Leading hypothesis: near alpha-tested grass does participate in the original shadow path. The generic Adanos shadow vertex path evaluates grass deformation, and its shadow pixel path applies the same ordered `lodClip` fade as the color path.
- Color and shadow passes must use the same grass distance fade/dither decision. A plant must not fade out visually while continuing to cast a full shadow.
- Staggered cascade refreshes can retain the previous frame's ordered-fade decision in a cascade that is not redrawn. Characterize this temporal lag against the oracle before forcing additional cascade refreshes; blind refresh amplification would defeat the staggered-shadow performance design.
- The shadow pass must use the same diffuse alpha cutout semantics as the color pass.
- If far-cascade grass shadows are too expensive, restrict them only after oracle comparison documents the visual difference; treat that as a deliberate performance deviation, not exact parity.

Validation: no dangling vegetation shadows beyond the color fade radius, no rectangular alpha-card shadows, and no large near-field shadow acne/peter-panning regression.

### Phase 7 — wind and flexibility

Status: not started.

Implement motion only after static correctness passes.

- Recover or synthesize per-vertex flexibility. If the embedded archetype does not contain a direct stream, use a documented approximation such as height-normalized flexibility, then validate visually.
- Implement the original-style grass bend:
  - bend about the plant base;
  - horizontal displacement increases with height/flexibility;
  - vertical drop preserves approximate blade length.
- Add body/push deformation only as a later separate feature.

Validation: static frame shape must remain correct with wind disabled; moving vegetation must not rotate whole patches as rigid cards.

### Phase 8 — performance hardening

Status: not started.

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
   - no new holes or distance popping;
   - no dangling grass shadows after the visible grass has faded.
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

- Is per-vertex flexibility recoverable from original archetype/material data, or must it be synthesized?
- What are the exact default/high-tier grass fade distances and thinning rules in the original configuration?
- Which shadow cascades, if any, include painted grass in the original, and does participation depend on vegetation tier?
- Is the matrix bottom-row tint packing the best long-term transport, or should vegetation move to an expanded/side-band instance stream when the instance layout is next redesigned?
- Does Adanos' CPU-side grass-instance upload pre-convert placement tint before storing it as float RGB? The shader evidence and exact-pose comparison currently favor direct byte/255 multiplication in linear HDR, so no gamma-space correction is applied unless contrary evidence appears.
