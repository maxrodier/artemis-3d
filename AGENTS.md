# Agent and Engineering Guide — Artemis 3D

## Legal asset boundary

- Never commit Gothic 3 assets or proprietary derived data: extracted files, cooked files, textures, meshes, animations, lightmaps, manifests generated from game data, or binary game resources.
- The runtime reads original `.pak` archives directly from the user's locally owned Gothic 3 installation. Do not copy those archives or extracted derivatives into this repository.
- Small generated test data may be committed only when it is original test fixture data, not derived from Gothic assets.
- The old cooked OBJ/PNG/BC7 asset pipeline and `tools-cook` module were deliberately removed. Do not reintroduce a baked asset dependency without explicit user direction.

## Verification commands

From the repository root:

```bash
mvn test
mvn clean package
```

The animation, physics, original-asset, world-index, and world-renderer regression suites are JUnit-discovered and run as part of `mvn test`. Asset-dependent suites are skipped when the original Gothic 3 data directory is unavailable.

Validation-enabled smoke run:

```bash
java -Dartemis.vulkan.validation=true -Dartemis.width=800 -Dartemis.height=600 \
  -Dartemis.dayMinutes=0 -Dartemis.originalRadiusSectors=1 \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar --headless --frames 5
```

Resize validation:

```bash
java -Dartemis.vulkan.validation=true -Dartemis.width=800 -Dartemis.height=600 \
  -Dartemis.dayMinutes=0 -Dartemis.originalRadiusSectors=1 -Dartemis.testResize=3 \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar --headless --frames 8
```

For both smoke runs, inspect output for `[vulkan error/validation]` or `[vulkan warning/validation]` lines; the expected count is zero. Ordinary `[vulkan memory]` telemetry is not a validation diagnostic.

For byte-identical before/after captures, add `-Dartemis.animTime=10 -Dartemis.dayMinutes=0 -Dartemis.autoExposure=false`; without a fixed animation time, two runs of the same build differ slightly.

## Runtime data location

The original game installation is configured by `-Dartemis.gothic3.install` or `ARTEMIS_GOTHIC3_INSTALL`. The path may be either the installation directory containing `Data/` or the `Data` directory itself. Defaults are the standard Linux Steam install locations under the current user's home directory.

Do not hard-code personal paths. Route new original-data paths through the same configuration. Capture, screenshot, shot-spec, RenderDoc-library, and tool paths must likewise be configurable; shared runtime capture locations are centralized in `ca.artemis.game.RuntimePaths`.

## Vulkan/threading rules specific to this tree

- Command pools are thread-confined. Parallel geometry recording deliberately uses one pinned single-thread executor per worker. Do not replace it with an unfixed thread pool unless command-pool ownership is redesigned.
- Renderer shutdown must close command buffers before their pools and must close shader modules explicitly. Modern `GraphicsPipeline` does not own shader modules.
- Framebuffer captures must be recorded into the normal post-chain command buffer and completed only after the post-chain frame fence is observed. Do not use `vkQueueWaitIdle` for ordinary capture completion.
- `vkDeviceWaitIdle` is currently used for resize/shutdown and is acceptable there; do not add it to normal per-frame synchronization.

## Shader/original-asset notes

- Shaders compile at runtime through shaderc. `ShaderUtils` supports recursive quoted `#include` resolution relative to classpath shader resources.
- `compile_shaders.sh` is a legacy convenience script and is not the primary runtime shader path.
- Original `.ximg` compressed mip chains are uploaded directly as matching Vulkan BC formats. Do not transcode them through PNG/BC7. The file payload is mip-smallest-to-largest; `WorldTextures` preserves that byte order and computes per-level offsets accordingly. Water normals are linear DXT5nm data (x in alpha, y in green), not sRGB diffuse textures.
- Static point lights are decoded directly from `.node` property sets. Keep that path independent of cooked files.
- `.xlmsh` files are LOD descriptors, not meshes. Preserve their ordered resource list, `LoDScale`, and aggregate bounding box when changing mesh loading.
- Painted `eCVegetation_PS` mesh streams are exact embedded copies of their source xcmsh geometry. They use the validated static-mesh `worldBakedMatrix` conversion and authored Direct3D-style UV coordinates directly: unlike pre-flipped static xcmsh uploads, do not flip vegetation V in `world.vert`/`shadow.vert`. Their composite atlases rely on ordinary repeat addressing, so the shared world sampler uses `REPEAT`. Placement colors are serialized little-endian BGRA but read as ARGB integer bits. RGB tint, LOD crossfade state, and backdrop clipping parameters travel in the dedicated per-instance metadata vec4 defined by `InstanceLayout`; instance matrices themselves must remain valid affine matrices.
- Instance normals must use inverse-transpose behavior under non-uniform scale. For Gothic rotation/axis-scale affine matrices, `world.vert` implements this as each matrix column divided by its squared length; plain `mat3(instance)` is only valid for uniform scale.
- Original blend mode 7 is additive brighten; mode 8 is occlusion-only/invisible in world rendering. Do not route either through conventional alpha blending.
- The deferred renderer is the only rendering path. The legacy forward-only pipeline/`artemis.forward` switch and the legacy entity-local mesh-basis path were removed; do not reintroduce parallel paths when changing pipeline variants or winding/conversion logic. The deferred HDR color alpha channel is not presentation opacity: sky is 0 and geometry carries the lighting resolve's ambient-light share for the GI composite. Preserve that meaning when changing `light.frag`, forward blending, or post passes. Forward/particle pipelines intentionally use RGB-only color write masks; do not re-enable alpha writes without redesigning the GI metadata flow.
- The deferred albedo attachment is intentionally `R8G8B8A8_SRGB`. GLSL sampling/input-attachment loads are linear; the format only controls 8-bit storage precision. Do not add manual gamma conversion around it.
- Main-camera depth is infinite reversed-Z in `D32_SFLOAT`: clear depth 0, `GREATER` compare, near depth 1, sky depth 0. Keep the finite cull/fog distance independent in CPU classification. Do not reverse the orthographic shadow maps; they remain clear depth 1 with `LESS`. Any shader that reconstructs positions or tests for sky must use the reversed-Z convention.
- Renderer visibility distances are fixed independent configuration, never derived from the resident sector radius or `worldSize`. Prefer `artemis.cullDistance` for CPU visibility (legacy alias `artemis.farPlane`), `artemis.fogNear`/`artemis.fogFar` for linear fog, and `artemis.viewEdge` for the Adanos view-edge dissolve. In Adanos fog the view edge is fixed geometric visibility and must not be shortened by overcast weather; weather affects density/colour instead. `worldSize` is only loaded-region metadata/spawn framing. The default is the full-resident visual world (`artemis.fullWorld=true`, radius 40); use `artemis.fullWorld=false` or an explicit small `artemis.originalRadiusSectors` for fast debugging. Java system properties must precede `-jar`. The bounded main visible-instance stream defaults to 262,144 instances (`artemis.instanceStreamCapacity`); dense full-world town views can exceed the former 65,536-instance debug cap.
- Positive hardware depth bias means closer under reversed-Z. Water and materials whose original shader sets `UseDepthBias` intentionally use the same positive color-pass bias; shadow-pass bias is separate and unchanged.
- Solid static world geometry in the deferred G-buffer is intentionally back-face-culled, matching the original world visual's one-sided rasterization. This is load-bearing, not a performance tweak: thatch roofs stack downward-facing underside sheets a few centimetres above some outer sheets, and two-sided rasterization lets those hidden sheets win depth as hard black angular patches. Painted vegetation, leaf/card materials, tree impostors, and octahedral impostor quads use the parallel two-sided G-buffer pipeline because those thin visuals must remain visible from either side. Do not collapse these variants into a single all-culled or all-two-sided pipeline.
  For validation only, `-Dartemis.staticCull=false` forces the two-sided pipeline and `-Dartemis.giDebug=5 -Dartemis.post=false` writes the reversed-Z depth probe into the HDR capture. Those switches are diagnostic tools, not alternate production render paths.
- Shadow-map images are deliberately shared frame-to-frame GPU resources, not per-frame-in-flight copies. The shadow render-pass external dependencies are part of the correctness design. Do not “fix” the missing per-frame arrays without replacing that synchronization design.
- The world material descriptor layout is bindless: one set per frame-in-flight, with bindings 1-4 as fixed-capacity texture tables indexed by the material index in draw push constants. There are no per-material descriptor sets. Binding 0 is the camera UBO, binding 5 atmosphere state, binding 6 sky view, bindings 7-9 and 12 forward-pass shadow samplers, binding 10 the local-light storage buffer, and binding 13 the scene-depth input attachment used by water. Shadow-pass pipeline layout compatibility depends on that shared layout even though the depth shaders sample only the diffuse texture. Unused texture-table slots are initialized to the fallback texture; do not leave them invalid unless partially-bound descriptor indexing is explicitly enabled. Texture streaming/eviction must defer table updates until no in-flight frame can reference the old slot contents.
- Visible world instances are compacted into a bounded contiguous per-frame stream controlled by `artemis.instanceStreamCapacity` (default 262,144 output instances). Shadow caster streams are independently budgeted per cascade by `artemis.shadowInstanceStreamCapacity` (default 65,536/65,536/131,072/262,144). Occupancy, saturation, and deterministic drop counts are exposed through the debug `/stats` endpoint and UI; overflow is still a memory/performance budget failure, not an invisible omission. Do not size runtime scratch streams from total indexed world population. `artemis.instanceCells=false` is the exhaustive geometry/shadow validation path. Painted vegetation is CPU-culled beyond the shader's zero-visibility grass fade plus its bounding radius in both color and shadow classification; the single authoritative distance is `WorldRenderer.VEGETATION_FADE_DISTANCE` (`artemis.vegetationFadeDistance`, default 150 m), passed to both color and shadow shaders by push constant. Do not compact instances that cannot contribute a pixel.
- Authored point-light payloads remain fully resident, but normal selection uses a 64 m spatial grid. `artemis.spatialLights=false` is the exhaustive validation path. Candidate indices are sorted before selection to preserve exhaustive ordering semantics.
- The normal attachment alpha channel classifies thin translucent alpha-tested foliage/cards for screen-space GI. Do not reuse it for unrelated data without updating the GI shaders.
- Low-poly world backdrop facts: `G3_World_Lowpoly_Landscape_01_SpG.node` has 351 entities/349 mesh entities, and the low-poly object `SPat` node has 8,386 mesh entities. Low-poly terrain xcmsh vertices are absolute world-baked coordinates; low-poly water tiles are local quads transformed by their entities. Backdrop placements use `worldBakedMatrix`. Mesh-set graph bit 512 marks low-poly terrain/object fragments inside the resident high-detail coverage square; shaders discard them only within the camera-dependent view-edge handoff distance so the same backdrop remains available beyond detailed rendering range. Water layers overlap (low-poly tiles 5 cm under the detailed sea, ocean and river meshes) and forward water writes no depth, so any of them may be drawn last. Their shading must therefore depend only on world position and on the depth of the water column, never on mesh UVs or on which layer it is: the low-poly water tiles carry no UVs, and using them painted flat water over the whole sea. Transparency comes from the scene depth, read as an input attachment in the forward subpass (binding 13). Backdrop mesh sets are excluded from sun-shadow caster collection.
- `tools/oracle_capture.sh` and `tools/compare_captures.py` are committed local validation tools. They must remain asset-free: never commit oracle/reference screenshots or copied game frames.
- The old cooked-animation/hero/collision gameplay path is removed. Pure synthetic physics tests remain and should still pass.

## Temporary module strategy

`artemis-vulkan-api`, `artemis-debug-core`, and `artemis-debug-http` are temporary in-repo copies. They should be extracted into standalone repositories only after the 3D renderer is validated against them. Changes to those modules must remain neutral/reusable rather than Gothic-specific.

## Persistent original-world index

- The visual streaming scan uses a derived metadata cache at `RuntimePaths.cacheDirectory()` (normally `~/.cache/artemis-3d`, outside the repository). It stores resource names, transforms, sectors, vegetation placement parameters, and lights — never mesh/image payloads.
- Do not commit generated index files. Use `-Dartemis.worldIndex=false` for the direct `.node` scan fallback, `-Dartemis.rebuildWorldIndex=true` after parser/schema changes, and `artemis.cacheDirectory`/`ARTEMIS_CACHE_DIRECTORY` to relocate it.
- Indexed startup checks archive names/sizes/mtimes, hashes the world-index scanner/parser implementation bytecode into the cache fingerprint, and writes through a uniquely named temporary file before atomically replacing the cache. `WorldIndex.VERSION` still discriminates deliberate record-schema changes.
