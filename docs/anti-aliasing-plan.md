# Task: add FXAA and SMAA to artemis-3d

Read `AGENTS.md` first. No AA code exists yet, and the renderer has no anti-aliasing at all.

## Working tree

Uncommitted work is present and wanted: sun-shadow fixes (4 cascades, `CascadeFitter`, PCF, leaf shadows,
push-constant bug), real-time clock with a 60 minute day, `artemis.shadowSunStep`. Do not revert or overwrite it.
See `docs/shadow-remediation-plan.md`. Ask the user whether to commit it before starting; do not commit unasked.

## Goal

- A small reusable "spatial AA" stage: one color image in, one color image out, handling its own resize.
- Two implementations, selected by `-Dartemis.aa=off|fxaa|smaa` (default `off`, which must render as today).
- Not for shadow maps or the G-buffer. No TAA or temporal shadow filter in this task (possible later work), so
  do not design history or jitter hooks now.

## Where it goes

`engine-render/.../render/post/`: `PostRenderer.recordCommandBuffer` runs GI, exposure meter, bloom, then the
composite (step 12) into `framebufferObject`, followed by `recordFramebufferCapture`.

With AA on, let composite write to an intermediate target and the last AA pass write to `framebufferObject`.
The swapchain and debug capture then keep working unchanged.

## Things that will bite

- `post_composite.frag` outputs `inverseSrgb(display)`, i.e. linear values. Detect edges on sRGB-encoded
  color/luma, and blend in linear. With `artemis.post=false` the output is raw HDR: skip AA there.
- The post render pass uses `LOAD_OP_DONT_CARE`. SMAA's edge and weight passes `discard`, so they need their own
  render pass that clears to (0,0,0,0).
- `PostShaderProgram`'s descriptor pool is full (12 sets per frame in flight). Give AA its own pool.
- Post pipelines have static viewports and are rebuilt on resize; AA pipelines and targets must be too, and
  descriptor sets rebound (see `PostRenderData.refreshTargets`).
- Post push constants are 16 bytes, fragment stage only. SMAA's `vec4(1/w, 1/h, w, h)` fits, but its vertex
  offsets need vertex-stage access (or compute them in the fragment shader).
- Shaders compile at runtime with shaderc; quoted `#include` is supported from classpath resources.

## Steps

1. Interface, plus FXAA as a single pass. A compact GLSL port of the published FXAA 3.11 approach is enough; check
   the license header if copying code.
2. SMAA 1x from the reference https://github.com/iryoku/smaa (MIT; checked commit `71c806a`). Vendor
   `SMAA.hlsl` (use its GLSL path), its `LICENSE.txt`, and the area/search lookup tables converted from
   `Textures/*.h` (take sizes from the headers). The repo is GPLv3, and MIT code is compatible. These are not
   Gothic assets, but tell the user that third-party binary tables are being added.
   Three passes: edges (RG8), blend weights (RGBA8), neighborhood blend.
   Check the texture-coordinate/Y convention: a wrong flip shows as missed or wrong blending on one edge slope.
3. Document the property in `README.md`.

## Verify

- `mvn test` and `mvn clean package`. Do not rebuild the jar while the user's game is running
  (`pgrep -af '^java .*game-0.0.1'`).
- Both validation smoke runs in `AGENTS.md`, each with `artemis.aa` = fxaa and smaa (the resize run matters).
- Compare off/fxaa/smaa captures with `--headless -Dartemis.dayMinutes=0 -Dartemis.autoExposure=false
  -Dautoscreenshots=100:/tmp/x.png`. A useful view is the shot-spec line
  `30,930,-132,82,180,-30,/tmp/view.png` with `-Dartemis.shotSpec=<file>` (roofs, rocks, trees).
  Zoom in on roof edges; check that the text overlay and foliage are not badly blurred.
- `off` must be pixel-identical to a capture taken before the change.
- Report GPU post time from the `[gpu]` log line for all three modes.

Neither FXAA nor SMAA is expected to fix shimmer on moving shadows or leaves; do not claim it does.
