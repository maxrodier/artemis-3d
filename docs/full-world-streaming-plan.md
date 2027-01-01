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

`MeshSet` already has `cellFirst`, `cellCount`, and `cellSphere` fields, but they are never populated. The classification path therefore falls back to scanning all instances.

### Instance buffers scale with total population

The per-frame visible-instance streams are sized from total loaded instances. At full-world scale, the rough fixed cost would be:

```text
CPU MeshSet instance data:
  1.23m x 20 floats x 4 bytes       approximately 98 MB

per-frame scratch stream:
  1.23m x 32 floats x 4 bytes       approximately 157 MB
  x 2 frames in flight              approximately 314 MB
```

This is before tree LOD expansion, geometry, textures, impostors, shadow streams, or temporary scan objects. It is wasteful even when it fits.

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

No proprietary assets or derived meshes/images are committed to the repository. The index may describe names, coordinates, sizes, counts, hashes, and dependencies; it must not embed copied asset payload data.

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
- Record startup time, classification time, shadow classification time, draw counts, visible instances, CPU memory, and approximate GPU memory for the current fixed-region loader.
- Decide initial budgets for active high-detail sectors, instance scratch memory, texture memory, geometry memory, and per-frame streaming upload time.

Exit criteria:

- reproducible scan report;
- reproducible baseline captures and performance numbers;
- explicit initial memory/frame budgets.

### Phase 1 — low-poly world backdrop

This is the first visible milestone and should happen before full streaming.

Tasks:

1. Parse and load `G3_World_Lowpoly_Landscape_01_SpG.node`. Parse and load the world border/ocean `SpG` content needed for map edges. Determine empirically whether these `SpG` mesh vertices are entity-local or world-baked before selecting `instanceMatrix` versus `worldBakedMatrix`. Do not assume they follow the high-detail landscape rule without validation. Resolve their `.xcmsh` resources and materials through the same original archive loader. Represent the low-poly backdrop as a separate render layer, not as part of the high-detail sector mesh sets. Establish the overlap rule between high-detail terrain and low-poly terrain:
   - hide low-poly tiles inside the high-detail radius;
   - or recover and implement the original switching rule;
   - validate that there is no z-fighting or double terrain at boundaries. Decouple low-detail visibility distance and fog/culling distances from `worldSize`. Validate horizon continuity, coastlines, ocean, and distant terrain color/fog against Adanos captures.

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
- fog/far-plane/detail-radius concepts no longer depend on loaded region radius.

### Phase 2 — persistent full-world sector index

Tasks:

- Build a deterministic world index keyed by sector grid coordinate.
- Include static `CStat` entities, dynamic `SHyb` layers, vegetation placements, trees, lights, mesh/material dependencies, entity bounds, and sector bounds.
- Include special world/low-poly `SpG` content as separately typed entries.
- Record full normalized resource paths rather than only basenames.
- Preserve patch-archive override ordering in the index inputs.
- Cache the index in a compact runtime-readable form so startup does not parse all 2387 node files every time.
- Version the cache format and include enough archive metadata to invalidate it when game data or parser behavior changes.

Open design choice: generate the cache offline with a tools module or generate it once on first run and store it in a user cache directory. Prefer a user cache directory for convenience unless deterministic build-time generation becomes necessary.

Validation:

- indexed counts match the independent scan totals;
- spot-check several sectors byte-for-byte against direct `.node` scans;
- restarting with a warm cache measurably reduces startup scan cost;
- index contains no copied mesh/image payload data.

Exit criteria:

- full-world dependency and placement information available without a full startup scan;
- sector coordinate lookup is fast and deterministic.

### Phase 3 — sector-local rendering representation

The current global-by-archetype mesh-set grouping must change before streaming.

Tasks:

1. Introduce a global immutable/mutable archetype cache:
   - geometry key;
   - LOD chain;
   - material dependencies;
   - bounds;
   - tree species data;
   - vegetation archetype data. Introduce sector-local instance batches:
   - sector key;
   - instance transform data;
   - world-space bounds;
   - archetype references;
   - vegetation/tree/static type;
   - lights. Implement a sector/cell/BVH spatial structure. Either populate the existing cell tables correctly or replace them with the new structure; do not leave both designs half-active. Keep the existing fixed-region visual output unchanged while using the new representation. Parallelize classification only after the data structure is correct; thread parallelism is not a substitute for spatial pruning.

Validation:

- same fixed-camera captures before/after the representation change, allowing only established nondeterminism;
- classification cost scales with active/visible content rather than total indexed world content;
- no instance duplication, missing edge-overlap geometry, or LOD-state corruption.

Exit criteria:

- renderer no longer requires a monolithic global mesh-set list;
- a bounded active set can be rendered without scanning inactive world content.

### Phase 4 — bounded visible-instance and shadow streams

Tasks:

- Replace total-population-sized instance streams with a bounded visible/active-instance scratch buffer.
- Track overflow explicitly and choose deterministic behavior: visible-set budget eviction, larger configured budget, or a frame-time-safe fallback.
- Keep per-frame buffers sized by the active streaming budget, not by total indexed world population.
- Use the spatial index for shadow caster collection in every cascade.
- Keep shadow cascade radii bounded independently of the loaded world size.
- Add counters for scanned cells, scanned instances, visible instances, stream occupancy, and overflow.

Validation:

- memory no longer scales with total world population;
- fixed-region captures remain equivalent;
- shadow casters are identical in test sectors compared with exhaustive validation mode;
- stream overflow is measurable and cannot silently drop content.

Exit criteria:

- per-frame CPU and memory scale with active/visible workload;
- exhaustive validation mode exists for debugging but is not the normal path.

### Phase 5 — asynchronous sector streaming

Tasks:

- Implement active-sector selection around the camera using separate radii for at least:
  - high-detail static geometry and vegetation;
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
- Queue GPU uploads through a controlled upload pipeline.
- Commit a bounded amount of work per frame to avoid hitches.
- Reference-count shared archetypes, materials, textures, tree species, and impostor atlases.
- Evict unused sector payloads and shared resources according to memory budgets.
- Defer Vulkan resource destruction until all frames that may reference the resource have completed.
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

### Phase 6 — vegetation-specific streaming

Painted vegetation needs a dedicated design because it is approximately 86% of full-world placements.

Tasks:

- Keep embedded vegetation archetype geometry in a global deduplicated cache.
- Keep vegetation placements sector-local; do not merge all placements for one archetype across the world.
- Use the original vegetation grid/region structure where possible instead of treating every plant like an independent large prop.
- Integrate distance fade, thinning, tint, and shadow behavior from `docs/painted-vegetation-plan.md`.
- Evaluate clustered/merged draws or GPU-side selection after the simpler sector-local path is correct.
- Decide and document the far-grass behavior so distant terrain does not shimmer or turn into screen-door noise.

Validation:

- vegetation memory scales with active sectors;
- close-up vegetation remains oracle-consistent;
- far vegetation does not produce objectionable checkerboarding or dangling shadows;
- classification cost no longer scales with the million-placement world total.

Exit criteria:

- painted vegetation streams as part of ordinary sector residency without dominating memory or frame time.

### Phase 7 — tree, material, and texture cache lifecycle

Tasks:

- Cache SpeedTree species globally by normalized resource path.
- Generate/bake tree mesh LODs and impostor atlases asynchronously or offline.
- Share one species cache across all sectors.
- Reference-count and evict infrequently used materials/textures within a configured memory budget.
- Avoid re-uploading shared materials when adjacent sectors stream.
- Consider an offline impostor bake cache keyed by species, impostor settings, resolution, and renderer version.

Validation:

- entering a new forest region does not produce a multi-second impostor-generation hitch;
- repeated sector transitions do not duplicate textures or tree atlases;
- texture/mesh memory remains below the configured budget or reports explicit pressure.

Exit criteria:

- tree/material streaming is incremental and bounded rather than startup-monolithic.

### Phase 8 — precision, edge cases, and full-world validation

Tasks:

- Validate rendering at the farthest Nordmar, Varant, coastal, and world-border coordinates.
- Look for transform jitter, shadow instability, fog errors, terrain seams, missing edge-overlap geometry, and floating-point artifacts.
- If float32 transform precision is insufficient, implement camera-relative rendering or a floating-origin system. Do not add it preemptively without evidence.
- Validate patch-only entities and dynamic `SHyb` layers in several towns.
- Extend `G3Node` support for additional compiled-node versions only when required by visual content.
- Add long camera routes that cross multiple sector boundaries and compare captures before/after streaming refactors.

Exit criteria:

- stable rendering at world extremes;
- no systematic edge-sector holes;
- repeatable full-world validation route.

### Phase 9 — gameplay scope separation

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

1. low-poly backdrop loading and overlap rule;
2. fog/far-plane/detail-radius decoupling;
3. full-world index;
4. sector-local representation and spatial culling;
5. bounded visible/shadow streams;
6. asynchronous sector streaming;
7. vegetation-specific optimization;
8. asynchronous tree/material cache lifecycle.

Do not begin by raising `artemis.originalRadiusSectors` to cover the whole map. That tests the worst possible monolithic path and conflates loading, visibility, fog, and memory scale.

## Open questions

- What is the exact original activation/culling relationship between high-detail landscape cells and the low-poly world backdrop?
- Are the low-poly `SpG` mesh vertices entity-local or world-baked?
- What are the precise roles of `.sec`, `.lrent`, `.lrgeo`, and their `.dat` companions in original streaming? The renderer may not need all of them for visual streaming, but they may contain authoritative sector/dependency metadata.
- Are dynamic `SHyb` layers strictly sector-grid-aligned, or do they need layer-level rather than sector-level residency?
- What memory budgets should be the defaults on the target development machine?
- Does the original use additional low-detail object/tree impostor layers beyond the systems already implemented?
- Is camera-relative rendering necessary at the map extremities, or is validated float32 precision sufficient?

## Acceptance criteria

The visual full-world milestone is complete when:

- the low-poly world backdrop, water, and borders are continuous;
- high-detail sectors stream around the camera without restarting;
- memory use is bounded by configuration rather than total world population;
- classification and shadow-caster collection do not scan inactive world content;
- vegetation streams without dominating memory/frame time;
- distant terrain, fog, and sky remain oracle-plausible;
- validation-enabled smoke, resize, teleport, and repeated sector-transition tests are clean;
- fixed-region captures remain regression-tested against pre-streaming references.
