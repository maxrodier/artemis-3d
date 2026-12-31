# Artemis 3D

Artemis 3D is a Java 25 / LWJGL Vulkan renderer and Gothic 3 reimplementation testbed. It currently loads a cooked Gothic 3 world, renders it with a deferred HDR pipeline, animates skinned characters, resolves authored lights and weather, and exposes a local HTTP debug-control interface.

## Legal asset provenance

**This repository must remain asset-free.** Gothic 3 game data, extracted game files, cooked binary derivatives, textures, meshes, animations, lightmaps, and other proprietary content must not be committed or copied into this repository.

The renderer is intended for use with assets extracted locally from a legally owned Gothic 3 installation. Anyone using this code must own the game and perform that extraction/cooking locally. The repository may contain loaders, cookers, format documentation, shaders, and original replacement code, but not the proprietary game data itself.

The runtime currently expects an external derived-data workspace. By default it uses the historical development path:

```text
~/Data/Gothic3_Remake
```

Override it with either:

```bash
-Dartemis.gothic3.root=/path/to/Gothic3_Remake
```

or:

```bash
ARTEMIS_GOTHIC3_ROOT=/path/to/Gothic3_Remake
```

That directory is expected to contain the existing cooked/extracted workspace layout, especially `assets/cooked`. Bootstrapping that layout directly from a stock Gothic 3 installation is not yet a polished one-command process; treat the current tree as an engine-development repository rather than an end-user installer.

## Repository layout

```text
artemis-vulkan-api   neutral low-level Vulkan API copy
artemis-debug-core   transport-independent debug command/resource model
artemis-debug-http   optional loopback HTTP debug transport
engine-core          windowing, input, math, animation primitives
engine-render        Vulkan renderer and render orchestration
game                 Gothic world loading, gameplay, assets, scenes
tools-cook           offline cooked-data generation tools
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

Some older engine/game tests are plain Java main-class tests rather than JUnit tests:

```bash
java -cp engine-core/target/classes:engine-core/target/test-classes \
  ca.artemis.engine.anim.AnimTests

java -cp game/target/test-classes:game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar \
  ca.artemis.game.physics.PhysicsTests

java -cp game/target/test-classes:game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar \
  ca.artemis.game.world.CollisionTests
```

`CollisionTests` reads the external cooked asset workspace.

## Running

```bash
java \
  -Dartemis.gothic3.root=/path/to/Gothic3_Remake \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar
```

Useful smoke-test properties/options:

```bash
java \
  -Dartemis.vulkan.validation=true \
  -Dartemis.width=800 \
  -Dartemis.height=600 \
  -Dartemis.dayMinutes=0 \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar \
  --frames 5
```

`--frames N` is translated into the existing `autoexit` harness. `-Dartemis.testResize=N` forces swapchain regeneration on frame `N`.

## Cooking external data

Cooked data is written to the external asset workspace, never to this repository:

```bash
java \
  -jar tools-cook/target/tools-cook-0.0.1-SNAPSHOT-jar-with-dependencies.jar \
  /path/to/Gothic3_Remake /path/to/Gothic3_Remake/assets/cooked
```

Texture cooking expects the ignored native executable:

```text
tools-cook/native/bc7tool/bc7tool
```

The source is vendored under `tools-cook/native/bc7tool` and can normally be built with:

```bash
cd tools-cook/native/bc7tool
g++ -O3 -o bc7tool bc7tool.cpp bc7enc.cpp lodepng.cpp
```

The executable itself is ignored and must not be committed. If it is absent, cooking skips BC7 texture generation and the runtime falls back for those textures, producing `not BC7_UNORM` warnings for stale placeholder DDS files.

## HTTP debug control plane

The default development game assembly includes the optional loopback HTTP debug service through Maven's active-by-default `dev-debug` profile. It binds only to `127.0.0.1`, requires a random per-process token, and writes output only beneath a configured capture directory.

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

If no port is configured, an ephemeral port is selected and printed at startup. Read the token from the token file:

```bash
TOKEN=$(cat target/artemis-debug/debug-token)
BASE=http://127.0.0.1:47672/debug/v1
```

Endpoints:

```text
GET  /resources
GET  /stats
GET  /requests/{id}
POST /framebuffer/capture?output=frame.png
POST /buffers/{resource}/dump?output=buffer.bin
POST /buffers/dump-all
```

Every request must include:

```text
X-Artemis-Debug-Token: <token>
```

Capture requests are asynchronous and return `202 Accepted`; poll `/requests/{id}` until the status is `completed` or `failed`. The HTTP thread never touches Vulkan objects directly. Commands execute on the render thread at frame boundaries.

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
```

## Renderer notes

- Runtime shader compilation uses shaderc through `artemis-vulkan-api`; quoted GLSL `#include` directives are resolved recursively from classpath shader resources.
- The entity pass is a multi-subpass deferred pipeline with geometry, lighting, forward, cascaded shadows, atmosphere LUTs, and local lights.
- Parallel secondary geometry recording uses one pinned single-thread executor per worker because command pools are thread-confined.
- The post chain produces an `R16G16B16A16_SFLOAT` composited image. Debug framebuffer captures copy that image into per-frame readback buffers and complete only after the corresponding post-chain fence is observed.
- Window/swapchain regeneration is supported; validation smoke tests should produce no `[vulkan ...]` validation lines.

## License

This project is licensed under the GNU General Public License v3.0. See [LICENSE](LICENSE).
