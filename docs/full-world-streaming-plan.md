# Full-world loading and streaming plan

## Problem statement

Artemis currently loads one configurable Gothic 3 region at startup. It does not stream the world. The visible world therefore ends outside the selected radius, even though the original game presents a continuous landscape approximately 6.9 x 6.5 km across.

The correct goal is **not** to make every mesh, texture, plant, and tree in the world simultaneously resident. The goal is a continuous visual world built from:

1. a low-detail world backdrop that can remain resident;
2. high-detail sectors streamed around the camera;
3. spatial culling and LOD so per-frame work depends on visible/active content, not total world population.

This document covers visual world loading and exploration. Gameplay streaming — collision, NPCs, quests, interactive state, scripts, navigation, sound, and dynamic simulation — is explicitly out of scope.

## Measured world scale

A scan of the patched original archives produced these counts:

```text
static CStat sectors:       2177
dynamic SHyb nodes:          210
entities:                 186,929

direct xcmsh placements:  110,875
xlmsh placements:           1,060
SpeedTree placements:      57,315
vegetation placements:  1,059,610
---------------------------------
total render placements:  1,228,860

authored point lights:      4,985
unique SpeedTree species:      93
```

The entity bounds are approximately x -412500..261160 cm and z -412500..210188 cm. The occupied sector grid spans roughly 6.9 x 6.5 km, although not every grid cell exists.

Painted vegetation alone accounts for about 86% of all render placements.

For comparison, the current Faring radius-5 test loads 149,054 instances. A naive full-world load multiplies that count by approximately 8.2.

## Current architectural constraints

### Per-frame classification scales with total world population

`WorldRenderer.classify` linearly walks every mesh set and every instance every frame. Shadow classification performs similar walks for each cascade. In the current Faring test the measured cost is roughly:

```text
main classification:   2.5-3.6 ms
shadow classification: 3.4-3.5 ms
```

A linear extrapolation to 1.23 million placements is not a precise prediction, but it is a useful lower-bound warning: tens of milliseconds of CPU work per frame before rendering. This is not viable.

`MeshSet` now has populated `cellFirst`, `cellCount`, and `cellSphere` tables: instances are reordered at load time into contiguous conservative 100 m sector-cell runs without duplicating geometry. Classification uses those cells for coarse frustum/light-volume rejection before scanning their instances. This is only the first spatial step — the mesh-set list itself is still monolithic and global, so full-world streaming still needs sector-local ownership rather than one global archetype list.

### CPU instance data scales with total population; scratch streams are now bounded

The persistent CPU-side `MeshSet` instance data still scales with loaded population. At full-world scale it would be roughly:

```text
CPU MeshSet instance data:
  1.23m x 20 floats x 4 bytes       approximately 98 MB
```

The per-frame visible-instance scratch stream no longer scales that way. It is a bounded compaction buffer controlled by `artemis.instanceStreamCapacity` (default 65,536 output instances, about 4 MiB per frame-in-flight), with deterministic overflow accounting. The fixed shadow-caster streams were already bounded at 150,000 instances per cascade and now report occupancy/overflow explicitly. This removes the former hundreds-of-MiB full-world scratch-stream failure mode, but it does not solve resident CPU instance data, geometry, textures, impostors, or scan-time objects.

### Geometry and texture memory are too large for monolithic upload

Measured uncompressed serialized payload sizes for referenced original mesh resources:

```text
direct xcmsh resources:       681.5 MiB
xlmsh LOD mesh resources:      88.9 MiB
combined unique mesh payload: 770.3 MiB
```

That excludes runtime conversion overhead, generated SpeedTree geometry, tree impostor atlases, textures, and renderer buffers. The original compressed archive volumes already contain hundreds of MiB of mesh and image data. A monolithic upload is therefore a multi-GB memory and startup-time problem, not just a CPU-culling problem.

### Loaded extent currently controls unrelated visibility parameters

`OriginalWorldLoader.worldSize` is derived from the selected radius. It feeds default far-culling and fog distances through `RenderConfig`. Increasing the radius enough to cover the map would incorrectly increase draw/fog distances as well. These must become independent concepts:

```text
resident world extent
high-detail streaming radius
low-detail backdrop visibility
CPU far-culling distance
fog distance
```

Reversed-Z means depth precision is no longer the primary blocker. Visibility scale and memory ownership are.

### The renderer assumes an immutable startup world

The current sequence is:

1. scan a fixed region;
2. upload all referenced geometry and materials;
3. create immutable mesh sets;
4. allocate fixed frame streams;
5. never unload anything.

There is no sector lifecycle, asynchronous asset pipeline, reference-counted cache, memory budget, or deferred destruction queue for GPU resources still used by in-flight frames.

### Material descriptor sets were fixed startup resources

The original renderer allocated one material descriptor set per material per frame-in-flight, once at startup, from a fixed pool of 4096 sets. That made the material count, texture lifetime, and descriptor-pool size accidental world-size limits.

The first bindless replacement is now implemented. The static/skinned world layout has one descriptor set per frame-in-flight. Bindings 1-4 are fixed-capacity runtime-indexed texture tables (4096 slots per material texture channel on the current high-end target), and the material index is supplied in the draw push constants. Unused slots are initialized to the fallback texture because partially-bound descriptor indexing is not yet enabled. The device-selection path explicitly requires sampled-image-array dynamic indexing and validates the per-stage sampled-image limit before pipeline creation.

This removes the frames-x-materials descriptor explosion and the fixed 4096-set pool dependency. It is not yet the complete streaming lifecycle: texture replacement/eviction still needs a slot owner, deferred updates after all in-flight frames retire, and preferably partially-bound/update-after-bind descriptor-indexing features. A per-sector descriptor-pool/freeing design remains only a fallback if the bindless lifecycle cannot satisfy streaming.

### The upload path is synchronous and queue-blocking

`GpuUploader` currently stages uploads, submits them on the graphics queue, and waits with `vkQueueWaitIdle`. Some one-time upload helpers instead submit and wait on a fence. Both are acceptable for startup-only loading and neither is acceptable as the normal streaming path.

Command pools are thread-confined, so upload workers cannot simply record on the startup command pool. Asynchronous streaming needs thread-owned command pools, a bounded staging ring, completion tracking through fences or timeline semaphores, and potentially a dedicated transfer queue. Upload completion must feed sector commit/eviction state rather than blocking the render queue.

### Local-light payload residency and selection are separate problems

`LocalLights` currently receives a flattened copy of all lights loaded at startup and scans that array every frame to select nearby lights. For the full world there are only about 4,985 authored point lights, approximately 160 KiB at 8 floats per light. The simplest correct rule is therefore:

- keep the complete authored light payload resident;
- make only light selection spatial.

This avoids a needless light-streaming system while removing the full-array scan as a world-scale dependency.

## Important original asset: low-poly world backdrop

The original archives contain a dedicated low-detail world representation:

```text
World/_Level/G3_World_Lowpoly_01_Levelmesh_01/
  G3_World_Lowpoly_Landscape_01_SpG.node
```

Scan result: approximately 351 visible entities, including low-poly landscape tiles and low-poly water tiles.

Also relevant:

```text
World/_Level/G3_World_Oceanmeshes_01/G3_World_Border_01_SpG.node
```

This strongly suggests the original presentation model: render a coarse world/water backdrop continuously, then stream detailed sectors over it near the camera.

The current loader ignores these files because it scans only `*_CStat.node` and `*_SHyb.node`.

## Target architecture

Use a layered architecture rather than a monolithic world object:

```text
persistent world index
  sector coordinate -> entities/resources/bounds/dependencies

global archetype caches
  xcmsh/xlmsh geometry
  SpeedTree species + LODs + impostors
  materials and textures
  vegetation archetype geometry

sector residency manager
  active high-detail sectors around camera
  asynchronous load/eviction
  per-sector instance batches

spatial visibility system
  sector/cell/BVH culling
  bounded visible-instance compaction
  spatial shadow caster selection

low-detail backdrop
  world landscape/water/border meshes resident or independently streamed
```

No proprietary assets or derived meshes/images are committed to the repository. The index may describe names, coordinates, sizes, counts, hashes, and dependencies; it must not embed copied asset payload data. Because even that metadata is derived from Gothic 3 data, the generated index cache must live in a user cache directory by default, never in a path inside this repository.

The renderer-side resource model should also become streaming-native:

```text
bindless or lifecycle-managed material descriptors
asynchronous bounded upload ring
thread-owned upload command pools
deferred destruction after in-flight frames
memory budgets fed by VMA statistics
```

## Rollout plan

### Phase 0 — measurement and oracle baseline

Before changing the world representation, establish repeatable evidence.

Tasks:

- Add or script scan tooling that reports the counts in this document from the patched VFS rather than one extracted directory.
- Capture fixed oracle comparison routes in at least:
  - Faring/Myrtana;
  - a coastal view;
  - a Nordmar snow region;
  - a Varant desert region;
  - a world-border/ocean view.
- Record startup time, classification time, shadow classification time, draw counts, visible instances, CPU memory, and GPU memory for the current fixed-region loader.
- Reuse VMA statistics for budget telemetry. The allocator already calculates them during shutdown leak diagnostics; expose or sample the same data deliberately rather than estimating GPU memory only from asset sizes.
- Decide initial budgets for active high-detail sectors, instance scratch memory, texture memory, geometry memory, descriptor/table capacity, and per-frame streaming upload time/bytes.

Exit criteria:

- reproducible scan report;
- reproducible baseline captures and performance numbers;
- explicit initial memory/frame budgets, including VMA-backed GPU memory measurement.

### Phase 1 — decouple visibility distances and aerial perspective inputs

This is a small independent prerequisite and should happen before backdrop loading. The backdrop cannot be validated correctly while loaded-region radius also controls fog and visibility distances.

Tasks:

1. Separate these concepts in configuration and renderer data flow:

   - resident world extent;
   - high-detail streaming radius;
   - low-detail backdrop visibility distance;
   - CPU far-culling distance;
   - fog/aerial-perspective distance;
   - shadow visibility distance.

2. Stop deriving fog/culling defaults directly from `OriginalWorldLoader.worldSize`.

3. Keep reversed-Z depth independent from CPU visibility distance. Infinite reversed-Z removes the classical far-plane precision problem, but it does not determine what content should be visible or fogged.

4. Cross-reference the atmosphere/aerial-perspective implementation in `light.frag` and the Batch-D camera-relative depth-reconstruction design before tuning horizon rendering. A continuous world horizon will expose weak aerial perspective much more clearly than the current small regions.

Validation:

- changing the loaded region radius no longer changes fog/culling behavior for the same camera;
- fixed-region captures remain equivalent when using equivalent explicit distances;
- horizon fog can be tuned independently from high-detail geometry residency.

Exit criteria:

- visibility configuration is explicit and independent;
- backdrop work has stable fog/culling semantics to build on.

### Phase 2 — low-poly world backdrop

This is the first visible world-scale milestone.

Tasks:

1. Parse and load `G3_World_Lowpoly_Landscape_01_SpG.node`.

2. Parse and load the world border/ocean `SpG` content needed for map edges.

3. Resolve their `.xcmsh` resources and materials through the same original archive loader.

4. Use `worldBakedMatrix` as the default transform hypothesis. Terrain, static meshes, and painted vegetation have all converged on that convention. Validate the hypothesis empirically for these `SpG` meshes rather than assuming it, but do not start from the older entity-local mirror path.

5. Represent the low-poly backdrop as a separate render layer, not as part of the high-detail sector mesh sets.

6. Establish the overlap rule between high-detail terrain and low-poly terrain:

   - prefer hiding low-poly tiles by high-detail sector coverage;
   - or recover and implement the original switching rule;
   - do not rely on depth testing to hide overlap: coplanar terrain can still z-fight even with reversed-Z.

7. Validate horizon continuity, coastlines, ocean, distant terrain color, and aerial perspective against Adanos captures.

Parser note: the low-poly world `SpG` file is already in the compiled-node family understood by `G3Node`. At least one unrelated `SpG` file uses unsupported container version 30. Implement that version only if a required visual asset needs it; do not let it block the world backdrop.

Validation:

- validation-enabled smoke and resize runs produce zero validation errors;
- fixed Faring view no longer terminates at the flat sky/world edge;
- high-detail terrain does not visibly double or z-fight against low-poly terrain;
- captures at the world edge show the intended border/ocean behavior;
- no significant frame-time regression in the existing Faring test.

Exit criteria:

- continuous distant terrain/water silhouette in the current fixed-region game;
- overlap behavior documented and validated;
- backdrop distances use the Phase-1 visibility configuration rather than region radius.

#### Phase 2 implementation status

A first backdrop implementation is now in the tree:

- the four relevant world-level nodes are scanned: low-poly landscape `SpG`, low-poly static-object `SPat`, world-border `SpG`, and oceanmesh `SHyb`;
- low-poly terrain, low-poly water, low-poly large objects, border geometry, and world ocean meshes are resolved through the original xcmsh/xshmat/ximg path;
- `worldBakedMatrix` is used for all of these placements. Direct mesh inspection supports the terrain hypothesis: low-poly terrain vertices are already in absolute world coordinates, while low-poly water tiles are local quad geometry placed by their entity transforms;
- 41 ordinary coastal `CStat` oceanmesh placements are included globally rather than only in the detail radius. This is a temporary scan-time decision because those shaped 150 m sector tiles are part of the continuous coastline;
- low-poly terrain is suppressed per fragment inside the high-detail landscape coverage square. Entirely covered terrain tiles are skipped on the CPU;
- low-poly object placements whose centers lie inside the high-detail static coverage square are suppressed. This is intentionally conservative but approximate because object bounds are not yet part of the scan index;
- backdrop mesh sets are excluded from sun-shadow caster collection;
- coarse low-poly water is lowered 5 cm below the coplanar detailed ocean surface as a temporary overlap-avoidance measure;
- ocean/deep-water meshes use a more opaque deep-water approximation than shallow rivers. This is a visual stopgap, not the original reflection/refraction/depth-absorption model.

Measured patched-archive facts now regression-tested in `G3PakTests`:

```text
low-poly landscape SpG:  351 entities, 349 mesh entities
low-poly object SPat:   8386 entities, 8386 mesh entities
world-border SpG:          3 entities,   1 mesh entity
low-poly tile 089:       2660 vertices, 2383 triangles,
                         world-baked x 90000..120000 cm, z -30000..0 cm
low-poly water tile 010:    4 vertices, local +/-25000 cm quad,
                         eCShaderWater material
```

Known Phase-2 gaps before this milestone can be called complete:

- water remains a first-order approximation: no scene reflection/refraction, depth absorption, sea swell, foam, sea-shelter mask, or sky-sea continuation past the world edge;
- the world-border mesh currently resolves to a masked material whose `G3_Misc_Fullalpha_01` texture has zero alpha in the compressed payload, so it renders invisible. Whether that is authored intent, an alpha semantic inversion, or a decoder/material-graph gap remains unresolved;
- terrain overlap suppression uses a square coverage approximation. Sector-aware streaming should replace it with exact active-sector/cell coverage;
- object overlap suppression uses entity centers until object bounds are available in the persistent index;
- scanning all sector nodes merely to find global ocean tiles and lights is temporary. Phase 3 exists precisely to remove that startup cost.

### Phase 3 — persistent full-world sector index

Tasks:

- Build a deterministic world index keyed by sector grid coordinate.
- Include static `CStat` entities, dynamic `SHyb` layers, vegetation placements, trees, lights, mesh/material dependencies, entity bounds, and sector bounds.
- Include special world/low-poly `SpG` content as separately typed entries.
- Record full normalized resource paths rather than only basenames.
- Preserve patch-archive override ordering in the index inputs.
- Cache the index in a compact runtime-readable form so startup does not parse all 2387 node files every time.
- Store the generated cache in a user cache directory, for example an XDG/cache-style application directory. Do not store it inside the repository or derive repository file paths from it. Even without asset payloads, it is derived Gothic 3 data.
- Version the cache format and include enough archive metadata to invalidate it when game data or parser behavior changes.

Open design choice: generate the cache offline with a tools module or generate it once on first run. In either case the output location rule is the same: user cache, never repository.

Validation:

- indexed counts match the independent scan totals;
- spot-check several sectors byte-for-byte against direct `.node` scans;
- restarting with a warm cache measurably reduces startup scan cost;
- index contains no copied mesh/image payload data;
- repository status remains clean after cache generation.

Exit criteria:

- full-world dependency and placement information available without a full startup scan;
- sector coordinate lookup is fast and deterministic.

#### Phase 3 implementation status

A first persistent index is now implemented:

- `WorldIndex` builds a versioned binary metadata cache in the user cache directory (`RuntimePaths.cacheDirectory()`, defaulting to an XDG-style cache location). The repository is never used as a cache location.
- Archive fingerprinting covers the Gothic 3 `.pak`/patch file names, sizes, and modification times. Parser/cache changes are handled by the explicit format version.
- The cache stores normalized resource paths, source-sector coordinates, transforms, vegetation placement parameters, point-light parameters, node provenance IDs, and typed render rows for static, dynamic, low-poly terrain/water/object, border, and ocean content.
- No mesh, image, material, or other asset payload bytes are stored. Even so, the cache remains outside the repository because the metadata is derived from Gothic 3 data.
- Painted vegetation no longer uses embedded vegetation geometry as its identity. `G3Vegetation` mesh metadata resolves to the source xcmsh archetype, and runtime geometry is loaded from that original xcmsh stream. The embedded streams remain useful regression evidence because they are exact copies of the source streams.
- A lazy in-memory sector lookup maps 100 m grid cells to stable row numbers for static/dynamic render rows, vegetation rows, and light rows. Backdrop rows are intentionally global/typed rather than sector-resident.
- First-run construction takes about 1.9 seconds on the current machine and writes roughly 85 MiB. A warm indexed startup reduced the same fixed-region load from about 2.9 seconds to about 1.9 seconds; the remaining cost is geometry/material upload rather than node parsing.
- `artemis.worldIndex=false` selects the direct node-scan fallback. `artemis.rebuildWorldIndex=true` forces regeneration. `artemis.cacheDirectory` or `ARTEMIS_CACHE_DIRECTORY` can relocate the cache.

Measured indexed facts on the current patched installation:

```text
nodes:                  2390 parsed (including world-level backdrop nodes)
render rows:           177986 total
static/dynamic rows:   169234 sector-indexed
backdrop rows:           8752 globally typed
vegetation rows:      1059610 sector-indexed
point lights:            4985 spatially indexed
lookup build:            ~0.07 seconds, 2111 occupied sectors
```

Validation currently covered by `WorldIndexTests`:

- cache path is outside the repository;
- exact render/vegetation/light/node counts;
- sector lookup row conservation;
- known-sector vegetation source coordinates, position, and xcmsh archetype;
- random-access render rows expose finite transforms and valid row types.

Known Phase-3 gaps:

- entity and sector bounds are not yet stored;
- material/texture dependency closure is not yet stored;
- the cache is flat rather than sectioned for partial file reads, though the in-memory row lookup is already sector-indexed;
- dynamic gameplay/template semantics are outside the visual streaming scope.

### Phase 4 — sector-local rendering representation and material descriptor lifecycle

The current global-by-archetype mesh-set grouping must change before streaming. Descriptor management must change with it; sector-local instances alone do not solve the fixed material-descriptor pool.

#### 4.1 Sector-local representation

Tasks:

1. Introduce a global archetype cache containing:

   - geometry key;
   - LOD chain;
   - material dependencies;
   - bounds;
   - tree species data;
   - vegetation archetype data.

2. Introduce sector-local instance batches containing:

   - sector key;
   - instance transform data;
   - world-space bounds;
   - archetype references;
   - vegetation/tree/static type;
   - light references.

3. Implement a sector/cell/BVH spatial structure. Either populate the existing cell tables correctly or replace them with the new structure; do not leave both designs half-active.

4. Keep the existing fixed-region visual output unchanged while using the new representation.

5. Parallelize classification only after the data structure is correct; thread parallelism is not a substitute for spatial pruning.

#### 4.2 Material descriptor lifecycle

Preferred direction: bindless materials/textures.

Tasks:

- Query and require/record the relevant Vulkan 1.2 descriptor-indexing features and limits explicitly: runtime descriptor arrays, partially bound descriptors, update-after-bind where needed, and per-stage/per-type descriptor limits.
- Replace one-descriptor-set-per-material-per-frame with a small number of global or frame-level descriptor sets.
- Address textures through stable material/texture indices pushed or read per draw. Keep material records compact enough for push constants, or use a storage-buffer table if they outgrow push-constant limits.
- Define safe lifetime rules for texture slots: eviction marks a slot dead only after all in-flight frames using it have completed.
- Keep a per-sector descriptor-pool/freeing design as a fallback only if bindless descriptor indexing is impossible on the target baseline.

Validation:

- same fixed-camera captures before/after the representation change, allowing only established nondeterminism;
- classification cost scales with active/visible content rather than total indexed world content;
- no instance duplication, missing edge-overlap geometry, or LOD-state corruption;
- material count can grow beyond the old fixed 4096-descriptor-pool model without startup failure;
- descriptor/table eviction during validation produces no validation errors or use-after-free.

#### Phase 4 implementation status

Implemented foundations:

- every archetype's instances are reordered into contiguous conservative 100 m sector-cell runs, with per-cell world-space spheres used by color-pass and shadow-caster classification;
- indexed and direct-scan loads produce the same sector-cell ownership rules; cells are keyed by the original source coordinates, not by transformed render-space signs;
- the fixed-region capture is unchanged after cell grouping;
- material descriptor sets no longer scale as frames x materials: one set per frame owns four bindless texture tables, indexed by a material index in the push constants;
- sampled-image-array dynamic indexing is an explicit device requirement, per-stage sampled-image capacity is validated, and a validation-enabled smoke run is clean;
- the pre/post bindless fixed-route capture differs by less than 0.005 mean absolute 8-bit channel units with zero pixels above a difference of 10.

Remaining Phase-4 gaps:

- mesh sets and geometry are still owned in a monolithic global list; cell grouping is spatial metadata, not sector-local asset residency;
- texture tables currently have fixed 4096-slot capacity and startup-only population;
- texture-slot replacement/eviction, partially-bound descriptors, update-after-bind, and deferred in-flight lifetime rules are not implemented;
- classification cost is reduced by coarse cells but still walks the global mesh-set list and cannot yet scale with an active streaming set.

Exit criteria:

- renderer no longer requires a monolithic global mesh-set list;
- a bounded active set can be rendered without scanning inactive world content;
- material descriptors have a streaming lifecycle rather than startup-only ownership.

### Phase 5 — bounded visible-instance, shadow, and light-selection streams

Tasks:

- Replace total-population-sized instance streams with a bounded visible/active-instance scratch buffer.
- Track overflow explicitly and choose deterministic behavior: visible-set budget eviction, larger configured budget, or a frame-time-safe fallback.
- Keep per-frame buffers sized by the active streaming budget, not by total indexed world population.
- Use the spatial index for shadow caster collection in every cascade.
- Keep shadow cascade radii bounded independently of the loaded world size.
- Keep the full authored point-light payload resident — only about 160 KiB for 4,985 lights — but select lights through the spatial index instead of scanning every light every frame.
- Add counters for scanned cells, scanned instances, visible instances, stream occupancy, selected lights, and overflow.

Validation:

- memory no longer scales with total world population;
- fixed-region captures remain equivalent;
- shadow casters are identical in test sectors compared with exhaustive validation mode;
- selected-light sets are stable under camera movement and match exhaustive validation;
- stream overflow is measurable and cannot silently drop content.

#### Phase 5 implementation status

Implemented:

- the main visible-instance stream is now a bounded contiguous compaction buffer rather than a total-population partition layout;
- `artemis.instanceStreamCapacity` controls the budget (default 65,536 output instances); zero or negative values select the exact worst-case requirement for the currently loaded fixed region;
- LOD-chain crossfade copies are included in worst-case sizing, and overflow is counted/reported instead of wrapping or corrupting spans;
- classification uses a two-pass cull/count/compact structure so all mesh LOD spans are contiguous inside the bounded stream;
- shadow streams report scanned cells/instances, occupancy, and overflow; coarse sector-cell rejection is active for caster collection;
- all 4,985 authored light records remain resident, but normal selection uses a 64 m spatial grid. Candidate order is sorted before selection, preserving the previous exhaustive ordering semantics exactly;
- `artemis.spatialLights=false` provides the exhaustive light-selection validation path, and `artemis.instanceCells=false` provides the exhaustive geometry/shadow validation path;
- counters now cover visible source instances, stream occupancy, scanned instances/cells, overflow, selected lights, and scanned light candidates.

Measured fixed-region validation:

- fixed-route capture difference remains negligible (about 0.003 mean absolute 8-bit channel units, no pixels above 10);
- validation-enabled smoke run: zero validation lines;
- forced capacity 1,000 produced deterministic reported overflow of 11,626 instances with no crash or validation failure;
- light selection at the Faring start view selected the same 10 lights while scanning 138 candidates instead of 4,985;
- exhaustive light mode selected the same 10 lights while scanning all 4,985;
- cascade-0 shadow output in the test view was identical with and without instance cells (5 instances); scanned instances fell from 15,687 exhaustive to 1,951 with cells.

Remaining gaps:

- scanning still walks the global mesh-set list even when cells reject most instance payloads;
- overflow policy is deterministic first-in-stream-order eviction, not yet distance/importance aware;
- shadow-cell equivalence has only spot validation, not an automated multi-cascade golden test;
- persistent CPU-side instance data still scales with total resident population until sector streaming lands.

Exit criteria:

- per-frame CPU and memory scale with active/visible workload;
- exhaustive validation mode exists for debugging but is not the normal path.

### Phase 6 — asynchronous upload pipeline and sector streaming

#### 6.1 Vulkan streaming prerequisites

Implement these before or alongside the first streamed sector; do not build streaming on synchronous startup upload helpers.

Tasks:

- Replace `vkQueueWaitIdle`-based streaming uploads with nonblocking completion tracking.
- Give every upload/recording worker its own command pool, preserving thread-confined command-pool ownership.
- Implement a bounded staging ring with explicit slot lifetime.
- Track completion using fences or timeline semaphores; prefer the simplest mechanism that expresses multiple in-flight upload batches accurately.
- Evaluate the transfer queue, but do not assume it is beneficial on every device. Graphics-queue asynchronous submission with correct overlap is acceptable if measurements favor it.
- Bound in-flight upload bytes and per-frame submission work.
- Defer Vulkan resource destruction until all frames and upload batches that may reference the resource have completed.
- Keep initialization-only synchronous helpers clearly separated from runtime streaming paths.

#### 6.2 Sector streaming

Tasks:

- Implement active-sector selection around the camera using separate radii for at least:

  - high-detail static geometry;
  - vegetation;
  - trees;
  - high-detail landscape;
  - dynamic visual entities.

- Load sectors on worker threads:

  - node parsing;
  - placement conversion;
  - xcmsh/xlmsh parsing;
  - material parsing;
  - vegetation decoding;
  - SpeedTree generation where not cached.

- Queue GPU uploads through the Phase-6.1 pipeline.
- Commit a bounded amount of work per frame to avoid hitches.
- Reference-count shared archetypes, materials, textures, tree species, and impostor atlases.
- Evict unused sector payloads and shared resources according to memory budgets.
- Handle rapid camera movement/teleportation without stale sector state or use-after-free.
- Add debug counters and a debug visualization for resident/loading/evicting sectors.

Validation:

- no validation-layer errors during load/eviction cycles;
- no leaks after repeated sector entry/exit cycles;
- no use-after-free or in-flight resource destruction;
- frame-time spikes remain within the selected streaming budget;
- teleporting across the map eventually reaches a correct stable state.

Exit criteria:

- continuous camera travel across region boundaries without restarting the game;
- bounded memory rather than monotonic growth;
- no perceptible large hitch when ordinary sectors stream in.

### Phase 7 — vegetation-specific streaming

Painted vegetation needs a dedicated design because it is approximately 86% of full-world placements. The first rule is simple: **grass does not need general sector-scale residency**.

Current high-tier grass is fully faded by 150 m. Vegetation residency should therefore be tied to the active vegetation-quality fade distance plus a streaming margin, not to the much larger static/tree sector radius. Once that rule is applied, most of the million-placement problem disappears from memory and classification concerns.

Tasks:

- Derive vegetation load/keep radii from the actual fade end distance and vegetation quality tier, with hysteresis/margin to avoid boundary thrashing.
- Keep embedded vegetation archetype geometry in a global deduplicated cache.
- Keep vegetation placements sector-local; do not merge all placements for one archetype across the world.
- Use the original vegetation grid/region structure where possible instead of treating every plant like an independent large prop.
- Integrate distance fade, thinning, tint, and shadow behavior from `docs/painted-vegetation-plan.md`.
- Evaluate clustered/merged draws or GPU-side selection after the simpler sector-local path is correct.
- Decide and document the far-grass behavior so distant terrain does not shimmer or turn into screen-door noise.

Validation:

- vegetation memory scales with the fade-distance residency set, not the sector-grid radius;
- close-up vegetation remains oracle-consistent;
- far vegetation does not produce objectionable checkerboarding or dangling shadows;
- classification cost no longer scales with the million-placement world total.

Exit criteria:

- painted vegetation streams as a bounded near-field system without dominating memory or frame time.

### Phase 8 — tree, material, texture, and light cache lifecycle

Tasks:

- Cache SpeedTree species globally by normalized resource path.
- Generate/bake tree mesh LODs and impostor atlases asynchronously or offline.
- Share one species cache across all sectors.
- Reference-count and evict infrequently used materials/textures within a configured memory budget.
- Avoid re-uploading shared materials when adjacent sectors stream.
- Consider an offline impostor bake cache keyed by species, impostor settings, resolution, and renderer version. Store it in the user cache directory under the same derived-data rule as the world index.
- Keep all authored point-light payload data resident and maintain only spatial selection state per frame.
- Revisit this phase once exact trees are the default; before that, exact-tree validation and legacy-tree removal take priority over cache sophistication.

Validation:

- entering a new forest region does not produce a multi-second impostor-generation hitch;
- repeated sector transitions do not duplicate textures or tree atlases;
- texture/mesh memory remains below the configured budget or reports explicit pressure using VMA-backed measurements;
- light selection remains stable when moving between towns with dense authored lights.

Exit criteria:

- tree/material streaming is incremental and bounded rather than startup-monolithic.

### Phase 9 — precision, shadows, edge cases, and full-world validation

Tasks:

- Validate rendering at the farthest Nordmar, Varant, coastal, and world-border coordinates.
- Look for transform jitter, shadow instability, fog errors, terrain seams, missing edge-overlap geometry, and floating-point artifacts.
- Validate the fixed shadow-light distance `K=5000` at world extremes. It should still cover approximately ±4 km, but this must be demonstrated rather than assumed.
- Cross-reference the cached/far static shadow-map design. A world-scale static shadow cache fits streaming well if it is re-rendered when relevant sectors change or the sun moves; define its sector invalidation granularity instead of treating cascades as the whole solution.
- Validate float32 precision quantitatively. At ±4 km, adjacent float32 steps in metres are roughly 0.5 mm, so camera-relative world transforms are not justified preemptively. Implement them only if measured artifacts require it.
- Independent of transform precision, evaluate the Batch-D camera-relative depth-reconstruction improvement as a cheap numerical-quality cleanup.
- Validate patch-only entities and dynamic `SHyb` layers in several towns.
- Extend `G3Node` support for additional compiled-node versions only when required by visual content.
- Add long camera routes that cross multiple sector boundaries and compare captures before/after streaming refactors.

Exit criteria:

- stable rendering at world extremes;
- no systematic edge-sector holes;
- repeatable full-world validation route.

### Phase 10 — gameplay scope separation

Do not mix gameplay requirements into the visual streaming implementation.

Future separate work includes:

- compiled physics/collision loading and streaming;
- terrain-height queries and character movement;
- dynamic entity lifecycle and templates;
- NPC/creature spawning and animation;
- interactive objects and persistent state;
- quests/scripts;
- navigation;
- sound and particles.

The visual streaming architecture should not prevent these systems, but they are not acceptance criteria for this plan.

## Immediate implementation order

Recommended first implementation sequence:

1. decouple fog/aerial-perspective distances from region and far-culling distances;

2. load the low-poly backdrop and implement sector-coverage overlap suppression;

3. build the full-world index in a user cache directory;

4. implement sector-local representation, spatial culling, and the bindless material descriptor lifecycle;

5. implement bounded visible-instance, shadow, and light-selection streams;

6. implement the asynchronous upload prerequisites, then asynchronous sector streaming;

7. implement vegetation residency tied to the grass fade distance;

8. implement tree/material cache lifecycle once exact trees are the default.

Do not begin by raising `artemis.originalRadiusSectors` to cover the whole map. That tests the worst possible monolithic path and conflates loading, visibility, fog, memory scale, descriptors, and upload synchronization.

## Open questions

- What is the exact original activation/culling relationship between high-detail landscape cells and the low-poly world backdrop?
- `worldBakedMatrix` is now validated for low-poly terrain placement in ordinary views, but object/water edge cases still need wider oracle comparison.
- What are the precise roles of `.sec`, `.lrent`, `.lrgeo`, and their `.dat` companions in original streaming? The renderer may not need all of them for visual streaming, but they may contain authoritative sector/dependency metadata.
- Are dynamic `SHyb` layers strictly sector-grid-aligned, or do they need layer-level rather than sector-level residency?
- What memory budgets should be the defaults on the target development machine, using VMA measurements rather than estimates?
- Does the original use additional low-detail object/tree impostor layers beyond the systems already implemented?
- Which descriptor-indexing features and limits should become hard device requirements for the bindless design?
- How should the far/static shadow cache be partitioned so sector streaming and sun movement invalidate the smallest useful region?
- Is validated float32 precision sufficient in practice at the map extremities, or do measured artifacts eventually justify camera-relative world transforms?

## Acceptance criteria

The visual full-world milestone is complete when:

- visibility distances are independent of loaded-region radius;
- the low-poly world backdrop, water, and borders are continuous;
- high-detail sectors stream around the camera without restarting;
- material descriptors, textures, geometry, and vegetation have explicit streaming lifecycles;
- runtime uploads are asynchronous and do not block the graphics queue with `vkQueueWaitIdle`;
- memory use is bounded by configuration and measured with VMA statistics rather than scaling with total world population;
- classification, shadow-caster collection, and light selection do not scan inactive world content;
- vegetation residency is bounded by its fade-distance relevance rather than the full sector radius;
- distant terrain, aerial perspective, and sky remain oracle-plausible;
- validation-enabled smoke, resize, teleport, and repeated sector-transition tests are clean;
- fixed-region captures remain regression-tested against pre-streaming references.
