# Sun shadow remediation plan

Assessed 2027-01-01. Scope: flickering and low-quality cascaded sun shadows.

Status: phases 0-3 and the camera-dependent leaf shadows from phase 4 are implemented. The rest of phase 4 is not.
Sections 1 and 2 describe the state before the change.

- With fixed sun steps of one 60 Hz frame of a 60 minute day and a still camera, changed ground pixels at the test view
  went from 2.4 % (original) to 0.04 % (phases 0-2) and 0.05 % (phase 3). Frozen-clock captures stay identical.
- The grid anchor sits at the camera, not at the cascade centre: tighter spheres put centres near the far planes.
- Leaf and tree cards face the light in the shadow pass. Before, at 30 degrees of downward pitch towards the sun side,
  the camera-facing cards turned edge-on to the sun and trees lost their ground shadows. Canopies are now darker.
- The optional stepped shadow sun (`phase 1`, second item) is available as `-Dartemis.shadowSunStep=<degrees>`, off by default.

## 1. Evidence

Stationary camera at `-115.6,-1083.1,43` (yaw 0, pitch -20), 15:30, 1280x720, auto-exposure off, headless.
Captures came from `POST /debug/v1/framebuffer/capture` about 1 s apart. "Changed" means a difference above 8/255
in the bottom 40% of the frame (ground only, no sky).

| Run | Changed ground pixels between captures |
|---|---|
| Default running clock (`dayMinutes=12`, the default at the time) | 1.7 - 2.4 % |
| Running clock, consecutive frames (`autoscreenshots`) | 2.0 % |
| `-Dartemis.dayMinutes=0` | 0.000 % |
| Running clock, `-Dartemis.noShadows=true` | 0.000 % |

The instability needs both shadows and a moving sun. It appears on shadow edges and in grass, and consecutive
frames differ about as much as frames 1 s apart, so it is per-frame shimmer rather than sun movement.

## 2. Root causes

### Flicker: the shadow grid pivots around the world origin

`EntityRenderData.updateCascades` builds the light view as `lookAt(L * 5000, origin)` and snaps the cascade centre to
whole texels in that basis. The snap only holds while `L` is constant. With the clock running, the basis rotates every
frame around the world origin, so the texel grid slides across geometry in proportion to its distance from the origin.

Calculated for the test view (about 1.1 km from the origin), 16:9, 2048 px, 1/60 s clock step:

| Cascade | Range | Texel | Grid drift per frame |
|---|---|---|---|
| 0 | 1-40 m | 4.7 cm | 19.5 cm = 4.1 texels |
| 1 | 40-160 m | 18 cm | 19.5 cm = 1.1 texels |
| 2 | 160-600 m | 68 cm | 19.5 cm = 0.28 texels |

The sampling phase in cascade 0 is therefore effectively random each frame. Drift grows further from the origin.

### Low quality

1. **Filtering.** `shadowTaps` does a 3x3 `texelFetch` box with binary comparisons and no bilinear weighting. This gives
   10 visibility levels and stair-stepped edges, and makes any grid movement more visible.
2. **Texel density.** Cascade 0 covers 40 m with one map (4.7 cm texels). The bounding sphere is centred at the middle of
   each slice, which is not the smallest sphere for this wide field of view (about 13 % wasted in cascade 0).
3. **Distant cascades.** 68 cm texels in cascade 2, a normal offset of 1.5 texels (about 1 m, detaches shadows), and
   casters with radius below 3 texels (about 2 m) dropped.

## 3. Remediation

### Phase 0: make it testable

- Move cascade fitting out of `EntityRenderData` into a pure class with no Vulkan dependency.
- Add a failing JUnit test: rotate the light by one frame's worth and assert that a point 1 km from the origin moves
  less than 0.25 texel relative to the grid. Also cover camera translation and rotation with a fixed light.
- Add a cascade-tint debug view so transitions and coverage are visible.

### Phase 1: stop the flicker (highest priority)

- Rotate the light basis around an anchor near the camera, not the world origin. Snap cascade centres relative to that
  anchor. Move the anchor rarely, by whole texels in light space, so that re-anchoring does not change the grid phase.
  At 40 m from the anchor, drift becomes about 0.1 texel per frame.
- If crawl is still visible, also update the shadow light direction in small steps (start at 0.1 degrees) while visible
  lighting stays continuous. Do this only with the local anchor: around the origin, each step would still jump the grid
  by about 2 m. Render all cascades from the same step to avoid mismatches at transitions.

### Phase 2: filtering

- Replace the box filter with bilinear-weighted comparison PCF (`textureGather` plus manual weights, which does not
  require linear filtering support for D32), using a 3x3 or 5x5 tent kernel.
- Avoid per-frame noise or rotated kernels: there is no temporal anti-aliasing to resolve them.
- Apply through `shadow_common.glsl` so deferred and forward paths stay identical.

### Phase 3: resolution and distribution

- Use the minimal bounding sphere for each frustum slice.
- Go to four cascades, starting at splits `12,40,160,600` with 2048 px. Cascade 0 texels become about 1.4 cm.
  This needs UBO, descriptor binding, caster stream and profiler changes, as the count of 3 is fixed in several places.
- Depth memory: 48 MiB now, 64 MiB with 4x2048, 192 MiB with 3x4096. Keep 4096 as an optional quality setting.
- Measure the extra caster pass on the GPU profiler and in dense town views before fixing the defaults.

### Phase 4: tuning and remaining artifacts

- Retune normal offset and depth bias per cascade after phases 2 and 3; check for acne and detached shadows.
- Blend the caster size cutoff, or lower it, if objects lose shadows visibly at cascade transitions.
- Camera rotation (from code reading, not captured): tree cards and SpeedTree leaves face the camera in `shadow.vert`,
  so their shadows change as the view turns. Evaluate a stable orientation against the visible silhouette.
- Keep the shared shadow images and their render-pass dependencies as described in `AGENTS.md`.

## 4. Acceptance

- Frozen clock, stationary camera: captures stay identical.
- Running clock, consecutive frames: changed ground pixels drop from about 2 % to below 0.2 % (provisional target,
  calibrate after phase 1). Also review by eye, since slow sun movement is legitimate change.
- Slow camera pan and walk: no edge crawl, no visible cascade seams.
- `mvn test` passes and both validation smoke runs in `AGENTS.md` report zero warnings and errors.
- Record GPU shadow-pass time before and after.

## 5. Workaround available now

```bash
-Dartemis.dayMinutes=0                                          # stops the shimmer (also stops time of day)
-Dartemis.shadowSize=4096                                       # sharper shadows, more GPU cost
```

GPU cost of the 4096 setting was not measured.
