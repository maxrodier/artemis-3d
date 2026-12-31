# Agent and Engineering Guide — Artemis 3D

## Legal asset boundary

- Never commit Gothic 3 assets or proprietary derived data: extracted files, cooked files, textures, meshes, animations, lightmaps, manifests generated from game data, or binary game resources.
- Cooked/generated assets belong in the external `Gothic3_Remake` workspace, not in this repository.
- `tools-cook/native/bc7tool/bc7tool` is an ignored local build artifact; do not commit it.
- Small generated test data may be committed only when it is original test fixture data, not derived from Gothic assets.

## Verification commands

From the repository root:

```bash
mvn test
mvn clean package
```

Plain Java test runners not picked up by JUnit:

```bash
java -cp engine-core/target/classes:engine-core/target/test-classes \
  ca.artemis.engine.anim.AnimTests
java -cp game/target/test-classes:game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar \
  ca.artemis.game.physics.PhysicsTests
java -cp game/target/test-classes:game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar \
  ca.artemis.game.world.CollisionTests
```

Validation-enabled smoke run:

```bash
java -Dartemis.vulkan.validation=true -Dartemis.width=800 -Dartemis.height=600 \
  -Dartemis.dayMinutes=0 \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar --frames 5
```

Resize validation:

```bash
java -Dartemis.vulkan.validation=true -Dartemis.width=800 -Dartemis.height=600 \
  -Dartemis.dayMinutes=0 -Dartemis.testResize=3 \
  -jar game/target/game-0.0.1-SNAPSHOT-jar-with-dependencies.jar --frames 8
```

For both smoke runs, inspect output for `[vulkan ` validation lines; the expected count is zero. Texture fallback warnings mentioning `not BC7_UNORM` are a separate cooked-texture issue, not Vulkan validation errors.

## Runtime data location

`GpuWorld.ROOT` is configured by `-Dartemis.gothic3.root` or `ARTEMIS_GOTHIC3_ROOT`. The historical fallback is `/var/home/maxime/Data/Gothic3_Remake`. Do not hard-code additional personal paths; route new external-data paths through the same configuration.

## Vulkan/threading rules specific to this tree

- Command pools are thread-confined. Parallel geometry recording deliberately uses one pinned single-thread executor per worker. Do not replace it with an unfixed thread pool unless command-pool ownership is redesigned.
- Renderer shutdown must close command buffers before their pools and must close shader modules explicitly. Modern `GraphicsPipeline` does not own shader modules.
- Framebuffer captures must be recorded into the normal post-chain command buffer and completed only after the post-chain frame fence is observed. Do not use `vkQueueWaitIdle` for ordinary capture completion.
- `vkDeviceWaitIdle` is currently used for resize/shutdown and is acceptable there; do not add it to normal per-frame synchronization.

## Shader/cooking notes

- Shaders compile at runtime through shaderc. `ShaderUtils` supports recursive quoted `#include` resolution relative to classpath shader resources.
- `compile_shaders.sh` is a legacy convenience script and is not the primary runtime shader path.
- If cooked files report bad magic/version, regenerate them externally with `CookMain`.
- BC7 texture generation currently needs a local C++ compiler or an existing ignored `bc7tool` binary.

## Temporary module strategy

`artemis-vulkan-api`, `artemis-debug-core`, and `artemis-debug-http` are temporary in-repo copies. They should be extracted into standalone repositories only after the 3D renderer is validated against them. Changes to those modules must remain neutral/reusable rather than Gothic-specific.
