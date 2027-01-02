# Artemis 3D

Artemis 3D is a Java 25 / LWJGL Vulkan renderer and Gothic 3 reimplementation testbed. It reads original Gothic 3 archives directly from a locally owned game installation and renders them with a deferred HDR pipeline, cascaded shadows, generated SpeedTree geometry, original compressed textures, authored point lights, weather, and a procedural atmosphere sky. It also exposes a local HTTP debug-control interface.

## Legal asset provenance

**This repository must remain asset-free.** Gothic 3 game data, extracted game files, cooked binary derivatives, textures, meshes, animations, lightmaps, and other proprietary content must not be committed or copied into this repository.

The runtime reads the original archives locally from a legally owned Gothic 3 installation. Anyone using this code must own the game and install it locally. The repository contains loaders, reverse-engineered format code, shaders, and original replacement code, but not the proprietary game data itself.

No baked mesh/texture workspace is required. In particular, the runtime does **not** use the old `Gothic3_Remake` cooked OBJ/PNG/BC7 pipeline.

## Original game installation

By default the loader looks for a Steam installation in:

```text
~/.steam/steam/steamapps/common/Gothic 3
~/.local/share/Steam/steamapps/common/Gothic 3
```

Override the location with either:

```bash
-Dartemis.gothic3.install=/path/to/Gothic3
```

or:

```bash
ARTEMIS_GOTHIC3_INSTALL=/path/to/Gothic3
```

The path may be either the game installation directory containing `Data/` or the `Data` directory itself. The loader opens the original `.pak`/patch archives in read-only mode.

## Repository layout

```text
artemis-vulkan-api   neutral low-level Vulkan API copy
artemis-debug-core   transport-independent debug command/resource model
artemis-debug-http   optional loopback HTTP debug transport
engine-core          windowing, input, math, animation primitives
engine-render        Vulkan renderer and render orchestration
game                 original Gothic archive loaders, world construction, scenes
```

`artemis-vulkan-api`, `artemis-debug-core`, and `artemis-debug-http` are intentionally temporary in-repository copies. They are being hardened against this demanding 3D renderer before extraction into standalone reusable repositories. Do not treat their exact package/API shape as stable yet.

## Building

Requirements:

- Java 25
- Maven
- a Vulkan-capable GPU/driver
- LWJGL natives resolved by Maven for the host platform

Build everything:

```bash
mvn clean package
```

Run tests:

```bash
mvn test
```

The animation, physics, original-asset, world-index, and world-renderer regression suites are JUnit-discovered and run as part of `mvn test`. Asset-dependent suites such as `G3PakTests` read the local original Gothic 3 installation and skip archive-dependent checks when it is unavailable.

## Running

```bash
java \
  -Dartemis.gothic3.install=/path/to/Gothic3 \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar
```

Useful smoke-test properties/options:

```bash
java \
  -Dartemis.vulkan.validation=true \
  -Dartemis.width=800 \
  -Dartemis.height=600 \
  -Dartemis.dayMinutes=0 \
  -Dartemis.originalRadiusSectors=1 \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar \
  --frames 5
```

`--frames N` is translated into the existing `autoexit` harness. `--headless` (or `-Dartemis.headless=true`) keeps the render window hidden while preserving the normal swapchain/render path. `-Dartemis.testResize=N` forces swapchain regeneration on frame `N`.

By default the original-world loader now loads the full visual world into memory. On the current
validation machine this takes about 7 seconds with a warm index, uses roughly 1.3 GiB of Vulkan
device memory for world assets, and sustains about 60 fps in ordinary Myrtana views. Select a
smaller debugging region explicitly with `-Dartemis.originalRadiusSectors=1` or disable the
full-world default with `-Dartemis.fullWorld=false`. Java system properties must appear before
`-jar`:

```bash
java \
  -Dartemis.fullWorld=true \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar
```

Additional original-world configuration:

```text
-Dartemis.originalCenterX=91000
-Dartemis.originalCenterY=5300
-Dartemis.originalCenterZ=-11500
-Dartemis.originalRadiusSectors=1
-Dartemis.originalVegetation=true
-Dartemis.originalSpeedTrees=true
```

Coordinates are original Gothic 3 centimetre units. An explicit radius overrides the full-world
default. The resident-region radius does not control fog or renderer visibility distances.

## Capture and diagnostic output paths

Route captures and headless validation dumps use `--output`, `-Dartemis.captureOutput`, or `ARTEMIS_CAPTURE_OUTPUT`. Their fallback is `<java.io.tmpdir>/artemis-capture`.

Interactive F12 screenshots are user artifacts rather than temporary validation output. They default to `$XDG_PICTURES_DIR/artemis-3d` when that variable is an absolute path, otherwise `~/Pictures/artemis-3d`. Override them with:

```bash
-Dartemis.screenshotDirectory=/path/to/screenshots
```

or `ARTEMIS_SCREENSHOT_DIRECTORY`.

The scripted shot harness reads `<java.io.tmpdir>/artemis_shots.txt` unless redirected with `-Dartemis.shotSpec` or `ARTEMIS_SHOT_SPEC`.

RenderDoc frame triggering is optional. Use `-Dartemis.renderdoc=<frame>` and either make `librenderdoc` resolvable through the platform/Java library path or provide an exact library with `-Dartemis.renderdoc.library=/path/to/librenderdoc.so` / `ARTEMIS_RENDERDOC_LIBRARY`.

A full day lasts 60 real minutes by default; change it with `-Dartemis.dayMinutes=<minutes>` (`0` stops the clock).

`-Dartemis.shadowSunStep=<degrees>` holds the shadows still until the sun has moved by that angle (default `0`: continuous).

`-Dartemis.shadowDebugCascades=true` tints surfaces red, green, blue and yellow by sun-shadow cascade.

`-Dartemis.aa=off|fxaa|smaa` selects spatial anti-aliasing of the final image (default `off`). `smaa` is [SMAA 1x](https://github.com/iryoku/smaa) (MIT, high preset), whose shader, license and lookup tables are in `engine-render/src/main/resources/shaders/aa/smaa/`. Neither mode is temporal, so neither is expected to stop shimmer on moving shadows or leaves. It has no effect with `-Dartemis.post=false`.

## Oracle comparison tooling

`tools/oracle_capture.sh` captures an Adanos `g3-camera-route-v1` file with matching frozen-time/origin/FOV defaults:

```bash
mvn package
tools/oracle_capture.sh /path/to/camera-route.txt /tmp/artemis-route 1440 900
```

`tools/compare_captures.py` compares equal-sized display-encoded PNGs and writes side-by-side/difference images:

```bash
python3 tools/compare_captures.py reference.png /tmp/artemis-route/route-0.png /tmp/comparison
```

Do not commit reference captures or proprietary frame content. These comparisons are local validation artifacts only. The screenshots remain approximations: the screen-space GI is a first-pass approximation without temporal accumulation or sky shelter, while original cloud weather placement, water reflection/refraction, normal/specular shading, and exact post-processing are not yet oracle-exact.

## HTTP debug control plane

The default development game assembly includes the optional loopback HTTP debug service through Maven's active-by-default `dev-debug` profile. It binds only to `127.0.0.1`, rejects non-loopback HTTP `Host` headers as DNS-rebinding protection, requires a random per-process token, and writes output only beneath a configured capture directory.

Release artifacts exclude the HTTP transport and its Jackson dependency:

```bash
mvn -Prelease clean package
```

The engine-side debug SPI/capture machinery remains compiled into the engine, but without `artemis-debug-http` no HTTP service is discovered or started.

Useful properties:

```text
-Dartemis.debug.http.enabled=true
-Dartemis.debug.http.port=47672
-Dartemis.debug.output.dir=target/debug-captures
-Dartemis.debug.http.token.file=target/artemis-debug/debug-token
```

If no port is configured, an ephemeral port is selected and printed at startup. Open `/debug/v1/ui` on that host/port for a browser control page. The static page itself is not secret, but every API operation still requires the token. Tokens are pasted into the page or supplied in the request header; they are not accepted in URLs. Read the token from the token file:

```bash
TOKEN=$(cat target/artemis-debug/debug-token)
BASE=http://127.0.0.1:47672/debug/v1
```

Browser UI:

```text
GET /ui
```

API endpoints:

```text
GET  /resources
GET  /stats
GET  /parameters
GET  /requests/{id}
POST /parameters?artemis.exposureBrightenStops=1.5&artemis.exposureDarkenStops=1.5
POST /framebuffer/capture?output=frame.png
POST /time-of-day?hour=12.0
POST /buffers/{resource}/dump?output=buffer.bin
POST /buffers/dump-all
```

Every request must include:

```text
X-Artemis-Debug-Token: <token>
```

Capture and parameter-update requests are asynchronous and return `202 Accepted`; poll `/requests/{id}` until the status is `completed` or `failed`. The HTTP thread never touches Vulkan objects directly. Commands execute on the render thread at frame boundaries. The currently supported live parameter keys are `artemis.exposureBrightenStops`, `artemis.exposureDarkenStops`, `artemis.exposureBrightenSeconds`, and `artemis.exposureDarkenSeconds`; the browser UI exposes them in its Exposure adaptation panel. Startup `-D` properties seed the initial values; live debug changes are not persisted across restarts.

Currently exposed buffer resources are deliberately small renderer resources:

```text
entity.camera[0]       entity.camera[1]
entity.atmosphere[0]   entity.atmosphere[1]
entity.lights[0]       entity.lights[1]
```

`post.framebuffer` is the composited HDR framebuffer capture resource. Asset-scale mesh and texture buffers are intentionally not exposed through this generic endpoint yet.

Example:

```bash
curl -X POST \
  -H "X-Artemis-Debug-Token: $TOKEN" \
  "$BASE/framebuffer/capture?output=frame.png"

curl -X POST \
  -H "X-Artemis-Debug-Token: $TOKEN" \
  "$BASE/buffers/entity.camera%5B0%5D/dump?output=camera0.bin"

# Set the renderer clock to noon:
curl -X POST \
  -H "X-Artemis-Debug-Token: $TOKEN" \
  "$BASE/time-of-day?hour=12.0"
```

## Renderer notes

- `G3Vfs`/`G3Pak` read the original `.pak` archives and apply patch-archive override ordering.
- `.node` files supply entity placements, vegetation, tree placements, and static point-light properties.
- `.xlmsh` descriptors provide ordered `.xcmsh` LOD chains, aggregate selection bounds, and `LoDScale`; runtime selection uses projected sphere area with hysteresis and short crossfades. `.xshmat` materials reference `.ximg` textures.
- Original compressed `.ximg` mip payloads are uploaded directly as matching Vulkan BC formats without PNG or BC7 transcoding. Diffuse data uses sRGB views; water bump textures use linear views and the original DXT5nm convention (x in alpha, y in green).
- `.spt` SpeedTree definitions are read from `Speedtrees.pak` and generated at runtime.
- Static point lights are decoded directly from original entity properties; no `lights.clit` or other cooked auxiliary file is used.
- Original blend modes are explicit: masked foliage uses alpha tests, conventional translucent materials use a depth-read-only forward pipeline, blend mode 7 uses additive brighten blending, and blend mode 8 is treated as occlusion-only/invisible geometry.
- Water uses original static/flowing bump textures scrolled in world space, fresnel, sun glints, a rippled sky reflection, absorption by the real depth of the water column (from the scene depth buffer), soft shorelines and a thin foam line. True reflection/refraction render targets, cloud reflections, swell and flow-direction control are not implemented yet.
- Runtime shader compilation uses shaderc through `artemis-vulkan-api`; quoted GLSL `#include` directives are resolved recursively from classpath shader resources.
- The entity pass is always the multi-subpass deferred pipeline with geometry, lighting, forward, cascaded shadows, atmosphere LUTs, and local lights; the legacy forward-only fallback/`artemis.forward` switch and the legacy entity-local mesh-basis path were removed. The lighting resolve stores an ambient/direct light share in HDR alpha for the GI composite. Forward and particle pipelines therefore write only RGB even though source alpha still participates in RGB blending. The albedo G-buffer is `R8G8B8A8_SRGB` so 8-bit diffuse precision is allocated perceptually rather than in linear light.
- The main camera uses an infinite reversed-Z `D32_SFLOAT` projection: near maps to depth 1, infinity to depth 0, sky is the zero-depth clear, and main-camera depth tests use `GREATER`. CPU visibility uses the fixed `artemis.cullDistance` default of 3400 m (legacy alias `artemis.farPlane`), independent of loaded-world size. Atmospheric visibility uses exponential height fog (`artemis.fogBaseDensity`, `artemis.fogOvercastGain`, `artemis.fogStart`, `artemis.fogHeight`, `artemis.fogReference`) plus a fixed `artemis.viewEdge` dissolve defaulting to 3000 m; overcast weather increases haze density but no longer pulls the geometric view edge inward. Orthographic sun-shadow maps intentionally remain standard-Z with `LESS` and a depth clear of 1.
- Water and original materials with `UseDepthBias` use positive reversed-Z hardware depth bias in the color pass. The fallback if calibrated captures still shimmer is a camera-ray offset in the vertex shader, not a return to standard-Z.
- Forward water, conventional translucent materials, and additive waterfalls sample the same cascaded sun shadows and authored local lights as the deferred lighting resolve. Sun cascades are shared frame-to-frame GPU resources rather than duplicated per frame in flight; updates are staggered by interval but forced when the snapped cascade centre, size, or light direction changes. Adjacent cascade samples are blended over the outer 15% of cascade 0/1 ranges. Shadow tuning is exposed through `artemis.shadowSplits`, `artemis.shadowUpdate`, `artemis.shadowRadiusScale`, and `artemis.shadowRecenterTexels`.
- The sun follows the oracle-derived two-hour direction keyframes: the original long day rises at 06:00 and sets at 22:00. The single dominant shadowed directional light uses the unclamped sun while it is above the horizon and the moon after sunset; there is no artificial 180-degree dawn/dusk azimuth sweep or horizon clamp. Direct light fades continuously through the transition, and moon shadow strength is budgeted by the direct-light share of direct plus sky light rather than remaining at full daytime strength.
- Atmospheric night sky brightness is graded separately from illumination: `artemis.nightSkyBrightness` (default 0.2) darkens only the displayed atmosphere, horizon haze, and atmospheric fog colour as the sun drops below the horizon. The sky-state ambient/direct light used by terrain is deliberately not scaled, so moonlit scene illumination stays independent of the visual sky-dome grade.
- Local-light selection reserves 16 of the 192 shader slots for temporal fade-out and uses distance hysteresis for the other 176 slots, reducing pop-in/out in dense towns. Tunables are `artemis.lightHysteresis`, `artemis.lightFadeRate`, `artemis.lightFadeSlots`, and `artemis.lightScale`.
- Bloom is additive rather than mixed against thresholded black, so the bloom strength no longer darkens non-blooming pixels. It is currently disabled by default (`artemis.bloomStrength=0`) because the wide sun/sky veil interferes with visual validation; re-enable it explicitly with `-Dartemis.bloomStrength=0.3`. Auto exposure is metered from the centre of the pre-exposure HDR scene with dark/bright trimmed histogram filtering and temporal adaptation. The oracle time-of-day exposure is only the reference baseline; the measured view can brighten or darken it by `artemis.exposureBrightenStops`/`artemis.exposureDarkenStops` (default 1.5 stops each), so interiors and dungeons adapt to viewed brightness while ordinary outdoor daylight/moonlight keep their validated exposure. `artemis.exposure` remains the base calibration (default 4.2), `artemis.nightExposure` the outdoor night baseline (default 18), and `artemis.maxExposure` the adaptive cap (default 64). Reference luminance calibration is `artemis.exposureReferenceDayLog`/`artemis.exposureReferenceNightLog`; adaptation time constants are `artemis.exposureBrightenSeconds`/`artemis.exposureDarkenSeconds` (defaults 1.5/0.6 seconds). Those four correction/time values are also live-tunable through `/debug/v1/parameters` or the debug UI without restarting the renderer. Disable all adaptation with `-Dartemis.autoExposure=false` or only the meter with `-Dartemis.meteredExposure=false` (the latter uses the time-of-day baseline without scene correction). A small oracle-derived twilight ambient floor (`artemis.nightFloorScale`, default 0.1) supplements the first-order moonlit-sky scattering.
- The deferred post chain includes a first-pass half-resolution screen-space GI/AO stage: the lit scene is box-filtered to half resolution, neighboring visible surfaces are gathered against the receiving tangent plane, RGB bounce and occlusion are edge-aware filtered separately, then upsampled and applied before bloom/tonemapping. Alpha-tested foliage/cards are marked as thin translucent occluders in the normal attachment so their bounce uses wrap/transmission instead of treating every leaf card as a solid wall.
- GI tuning is intentionally explicit: `-Dartemis.gi=true`, `artemis.giRadius=2.5`, `artemis.giStrength=8.0`, `artemis.aoStrength=1.0`, `artemis.directGiShare=0.45`, `artemis.directAoShare=0.15`, and `artemis.giDebug=0..5`. The atmosphere ground-albedo stand-in was lowered to `artemis.groundAlbedo=0.3` now that explicit surface bounce exists. Missing versus Adanos remain temporal reprojection/accumulation, sky shelter/cave reach, light-probe shares, capsule visibility, and the exact composite share model.
- Parallel secondary geometry recording uses one pinned single-thread executor per worker because command pools are thread-confined.
- The post chain produces an `R16G16B16A16_SFLOAT` composited image. Debug framebuffer captures copy that image into per-frame readback buffers and complete only after the corresponding post-chain fence is observed.
- Window/swapchain regeneration is supported; validation smoke tests should produce no `[vulkan ...]` validation lines.
- The old cooked-animation/hero/collision gameplay path has been removed. Restoring gameplay requires direct original-animation and original-collision loaders; those are separate future work.

## License

This project is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
