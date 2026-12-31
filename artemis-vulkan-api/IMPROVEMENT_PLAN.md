# Vulkan API Improvement Plan

This document tracks correctness fixes, architectural improvements, and testability work for the `artemis-vulkan-api` module.

The engine currently targets **Vulkan 1.2** as its baseline. New architecture should therefore use the Vulkan 1.2-compatible model: classic render passes/framebuffers and pre-1.3 synchronization. Vulkan 1.3/1.4 features may later be added only as optional capability paths.

## Recommended implementation order

1. Fix definite memory leaks and the descriptor index bug.
2. Add centralized Vulkan result checking.
3. Add builder validation and rollback/cleanup for partial construction.
4. Implement physical-device, queue-family, extension, and feature selection for Vulkan 1.2.
5. Correct surface/swapchain lifecycle and resize recreation.
6. Add real buffer mapping/staging abstractions.
7. Implement frame submission/synchronization.
8. Expand pipeline/shader/descriptor APIs as the first renderer requires them.

The first four items are foundational correctness work. The rest should be driven by the minimal clear-screen renderer rather than designed too far in advance.

---

## 1. Definite bugs and leaks

- [x] **Fix descriptor binding writes**

  `CommandBuffer.bindDescriptorSetsCmd` writes every descriptor set handle to index `0`:

  ```java
  pDescriptorSets.put(0, descriptorSets[i].getHandle());
  ```

  Only the last descriptor set survives. The write index should be `i`.

  File: `src/main/java/ca/artemis2d/vulkan/api/commands/CommandBuffer.java`

- [x] **Fix native memory leak in `DescriptorPool`**

  `DescriptorPool.Builder` uses `MemoryUtil.memAllocLong(1)` but never frees the allocation.

  File: `src/main/java/ca/artemis2d/vulkan/api/descriptor/DescriptorPool.java`

- [x] **Fix native memory leak in `SurfaceSupportDetails`**

  `fetchSurfacePresentModes` calls `MemoryUtil.memCallocInt(count)` twice. The first allocation is discarded and leaked.

  File: `src/main/java/ca/artemis2d/vulkan/api/framebuffer/SurfaceSupportDetails.java`

- [x] **Fix native memory leak in `VulkanMemoryAllocator`**

  `VmaAllocatorCreateInfo` is allocated with plain `calloc()` instead of stack allocation or explicit cleanup.

  File: `src/main/java/ca/artemis2d/vulkan/api/context/VulkanMemoryAllocator.java`

- [x] **Fix push-constant memory leak in pipeline layout creation**

  `GraphicsPipeline.createPipelineLayout` allocates a `VkPushConstantRange.Buffer` without using the `MemoryStack` and never frees it. The individual range copying should also be simplified.

  File: `src/main/java/ca/artemis2d/vulkan/api/pipeline/GraphicsPipeline.java`

- [x] **Check all Vulkan/VMA call results**

  Important unchecked calls include:

  - `vmaCreateBuffer`
  - `vkCreateSwapchainKHR`
  - `vkGetSwapchainImagesKHR`
  - `vkEnumeratePhysicalDevices`
  - surface capability/format/present-mode queries
  - `vkQueueSubmit`
  - `vkQueueWaitIdle`

  Files:

  - `src/main/java/ca/artemis2d/vulkan/api/memory/VulkanBuffer.java`
  - `src/main/java/ca/artemis2d/vulkan/api/framebuffer/Swapchain.java`
  - `src/main/java/ca/artemis2d/vulkan/api/commands/CommandBufferUtils.java`

- [x] **Make shader compiler cleanup exception-safe**

  `ShaderUtils` releases the shader compiler only on the success path. Compilation failures throw before cleanup.

  Also review the lifetime of `Spirv`: `vkCreateShaderModule` copies bytecode during creation, so the shaderc result can usually be released much earlier than shader-module destruction.

  File: `src/main/java/ca/artemis2d/vulkan/api/pipeline/ShaderUtils.java`

- [x] **Add rollback cleanup for partial-construction failures**

  Examples:

  - `FramebufferObject.Builder` creates images, then image views, then framebuffers. If a later step fails, earlier objects leak.
  - `Swapchain.Builder` creates a swapchain, then dependent objects without rollback.
  - `VulkanContext` leaks earlier objects if a later initialization step throws.
  - `GraphicsPipeline` leaks its pipeline layout if graphics-pipeline creation fails.

- [x] **Fix small API defects**

  - Rename `VulkanBuffer.getLenght()` to `getLength()`.
  - Rename `VulkanImage.Builder.setTilling()` to `setTiling()`.
  - Correct the `VulkanSampler` failure message; it currently says pipeline layout.
  - Use 64-bit-compatible sizes/offsets where Vulkan expects them instead of `int`.

---

## 2. Device and queue selection

- [x] **Implement real physical-device selection**

  `DeviceManager.selectPhysicalDevice()` currently returns the first device.

  Required work:

  - Check that the device supports Vulkan 1.2.
  - Handle zero physical devices clearly.
  - Score devices by type and capability.
  - Filter by required queue families.
  - Filter by required extensions.
  - Filter by required features.
  - Support a debug override to force a device.

  File: `src/main/java/ca/artemis2d/vulkan/api/context/DeviceManager.java`

- [x] **Implement explicit queue-family roles**

  The engine currently uses queue family `0` and treats it as the graphics queue.

  Required roles:

  - graphics queue
  - present queue
  - transfer queue
  - optional compute queue

  Handle the case where graphics and present families differ. This affects swapchain sharing mode and synchronization.

  File: `src/main/java/ca/artemis2d/vulkan/api/context/VulkanDevice.java`

- [x] **Stop enabling every supported device feature**

  `VulkanDevice` passes `physicalDevice.getFeatures()` directly into device creation. Instead, Artemis should declare only the features it actually needs.

- [x] **Model device extensions explicitly**

  `VK_KHR_swapchain` is currently hardcoded. Introduce a structured required/optional extension model so future headless/offscreen and extension-dependent paths are possible.

---

## 3. Instance and context design

- [x] **Introduce a Vulkan context configuration/builder**

  `VulkanContext` currently hardcodes validation behavior, application names, physical-device selection, command-pool creation, queue selection, and surface behavior.

  File: `src/main/java/ca/artemis2d/vulkan/api/context/VulkanContext.java`

- [x] **Implement core validation-layer support**

  Validation-layer availability is checked before instance creation, validation can be enabled through context/game configuration, and a `VK_EXT_debug_utils` messenger reports validation, general, and performance warnings/errors.

- [x] **Add validation object naming**

  `VulkanObjectNamer` assigns `VK_EXT_debug_utils` names when validation is enabled. The context names its primary
  graphics command pool, and the sprite renderer names important textures, buffers, descriptor resources, pipelines,
  swapchains, command buffers, semaphores, and fences. Naming is diagnostic metadata and is a no-op when validation is
  disabled.

- [ ] **Add richer error context**

  Vulkan exceptions include operation and result information, but they generally do not yet include object names,
  resource sizes/formats, or renderer-frame context. Add selective context where it materially improves diagnosis
  without turning thin Vulkan wrappers into hidden policy objects.

- [x] **Make surface/swapchain recreation coordinated**

  Surface snapshots can now be queried without replacing the active snapshot and are adopted only after successful
  renderer-side recreation. The sprite renderer handles zero-sized extents through an explicit suspended state, creates
  replacement resources before committing them, passes the previous swapchain as `oldSwapchain`, reuses compatible
  render passes, and uses dynamic viewport/scissor state so ordinary extent changes do not require pipeline recreation.
  Recreation still uses a conservative device-idle wait; replacing that wait with a safe deferred-retirement model
  remains future phase-four work.

---

## 4. Swapchain and surface

- [x] **Correct surface extent selection**

  `chooseSurfaceExtent` currently always uses the framebuffer size and ignores the standard `currentExtent` behavior. Vulkan requires using `currentExtent` unless it is `0xFFFFFFFF`.

  File: `src/main/java/ca/artemis2d/vulkan/api/framebuffer/SurfaceSupportDetails.java`

- [x] **Make swapchain creation configurable**

  Current limitations:

  - present mode can be selected with FIFO fallback
  - image usage and composite alpha are validated against surface capabilities
  - present mode/composite alpha can be overridden explicitly
  - explicit non-owning `oldSwapchain` replacement is supported and validated against the same surface
  - acquisition and presentation expose typed acquired/suboptimal/timeout/not-ready/out-of-date outcomes instead of
    requiring renderers to consume raw Vulkan result integers

  File: `src/main/java/ca/artemis2d/vulkan/api/framebuffer/Swapchain.java`

- [x] **Clarify swapchain image ownership**

  `Swapchain.getImages()` throws `UnsupportedOperationException` even though the object stores an empty image array. Swapchain images are owned by Vulkan; we own only dependent image views/framebuffers. The API should express that ownership directly.

---

## 5. Memory and resource management

- [x] **Expand `VulkanBuffer` into a usable buffer abstraction**

  The buffer API now supports explicit mapping/unmapping, persistent mapping, flush/invalidate, offset writes,
  structured-value writes, 64-bit size validation, explicit allocation intent, staging upload, and device-local buffer
  creation helpers. Broader streaming/ring-buffer allocation policy remains future renderer-driven work.

  File: `src/main/java/ca/artemis2d/vulkan/api/memory/VulkanBuffer.java`

- [x] **Model allocation intent explicitly**

  Replace raw numeric memory usage values with a clear allocation model such as:

  - `GpuOnly`
  - `CpuToGpu`
  - `GpuToCpu`
  - `Staging`

  These map internally to VMA usage/allocation flags. Persistent mapping is modeled as an explicit `VulkanBuffer`
  operation rather than as a separate allocation intent.

- [x] **Model coherent/non-coherent memory behavior**

  The API currently hides whether memory writes require flushing or reads require invalidation. This must become explicit once mapped uniform/staging buffers exist.

- [x] **Add explicit device-to-host buffer readback mechanics**

  `BufferReadbacks` copies validated transfer-source ranges into temporary host-readback buffers using explicit
  one-time copy submissions, completion fences, and memory invalidation. The helper intentionally returns raw bytes;
  resource interpretation belongs to renderer/debug tooling. Callers remain responsible for choosing stable frame
  synchronization points.

- [ ] **Implement dedicated-transfer-queue streaming deliberately**

  Device selection already identifies a transfer queue family, but initialization uploads currently use the graphics
  queue conservatively. Dedicated-transfer uploads should be introduced only with a real asynchronous streaming use
  case and an explicit ownership model: either correct queue-family release/acquire barriers or deliberate concurrent
  sharing, plus semaphore/fence ordering into graphics use. Using a separate transfer queue without those semantics
  would be worse than the current conservative path.

---

## 6. Command buffers and submission

- [x] **Replace synchronous one-off submission with real submission primitives**

  `executeOneTimeCommands` now records batches into one command buffer, submits them once, and waits on a temporary
  completion fence instead of calling `vkQueueWaitIdle`. Texture transition/copy/final-transition sequences and
  multi-buffer staging copies use this batched path.

  Required work completed:

  - queue submission/presentation now have explicit checked primitives
  - fences support timeouts/status and semaphores express queue ordering
  - frames in flight are implemented by the vertical-slice renderer
  - initialization waits are isolated in synchronous one-time utilities

  File: `src/main/java/ca/artemis2d/vulkan/api/commands/CommandBufferUtils.java`

- [ ] **Expand command-buffer operations**

  Non-indexed/indexed drawing, push constants, multi-buffer vertex binding, configurable index offsets/types,
  command-buffer reset/reuse, combined buffer/image pipeline-barrier submission, host-visible recording-state
  validation, queue-submission recording validation, and primary execution of recorded secondary command buffers now
  exist. Remaining work includes indirect drawing, higher-level subresource barrier modeling, and batch allocation of
  command buffers.

  File: `src/main/java/ca/artemis2d/vulkan/api/commands/CommandBuffer.java`

- [x] **Model command-pool threading and frame ownership**

  The current single-threaded renderer model is now explicit and enforced: command pools are thread-confined to their
  creating thread, command-buffer allocation/recording/reset/destruction is rejected on other threads, and renderer
  command buffers, acquire semaphores, and fences are grouped by frame-in-flight index. Reset/mutation is allowed only
  after the frame fence is observed complete. Multithreaded recording, if ever added, should create additional
  thread-confined pools rather than weakening this rule.

---

## 7. Pipeline and shaders

- [x] **Validate pipeline-builder state before calling Vulkan**

  Examples of invalid configurations:

  - no shader modules
  - missing render pass
  - zero dimensions or invalid formats
  - tessellation state with invalid/default patch-control points
  - inconsistent viewport/scissor/dynamic-state combinations
  - empty color-blend attachments
  - invalid vertex input combinations

  File: `src/main/java/ca/artemis2d/vulkan/api/pipeline/GraphicsPipeline.java`

- [ ] **Add pipeline caching/creation strategy**

  Eventually support:

  - `VkPipelineCache`
  - serialized cache data
  - asynchronous/off-thread pipeline creation where appropriate
  - pipeline creation feedback where available

- [ ] **Expand shader compilation/loading**

  Current shader compilation is resource-path-only GLSL with no compiler options.

  Useful additions:

  - include directories
  - preprocessor definitions
  - optimization levels
  - target Vulkan/SPIR-V environment
  - caching compiled SPIR-V
  - loading precompiled SPIR-V
  - better diagnostics with file/line information

  File: `src/main/java/ca/artemis2d/vulkan/api/pipeline/ShaderUtils.java`

---

## 8. Descriptors

- [x] **Generalize descriptor updates**

  Descriptor updates now use a type-safe `DescriptorType` model and support consecutive descriptor arrays plus multiple
  independent writes in one update call. Java-side validation checks binding existence, array bounds, write type,
  buffer ranges, and buffer/image/sampler payload compatibility against the descriptor-set layout before calling
  Vulkan. Descriptor copies, immutable samplers, and texel buffers remain future work.

  Files:

  - `src/main/java/ca/artemis2d/vulkan/api/descriptor/DescriptorSet.java`
  - `src/main/java/ca/artemis2d/vulkan/api/descriptor/DescriptorSetLayout.java`

- [x] **Define descriptor lifetime semantics**

  Descriptor sets are pool-owned by default. Pools can opt into individual freeing through
  `VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT`; the pool retains its creation flags, explicit frees are
  idempotent, illegal individual frees are rejected, and later writes are rejected.
  The sprite renderer uses persistent per-frame-in-flight descriptor sets referencing per-frame uniform buffers.
  Pool reset and transient descriptor caching remain future work.

---

## 9. API consistency and testability

- [x] **Standardize resource destruction/ownership**

  Owning Vulkan resource wrappers now implement `AutoCloseable` through the shared `NativeResource` template-method
  base class. `close()` is idempotent, subclasses implement `closeResource()`, and wrappers retain the device,
  allocator, instance, or command-pool references required for destruction. Construction rollback and renderer
  shutdown use explicit reverse dependency order. Descriptor sets remain an intentional exception because they are
  pool-owned by default; explicit `DescriptorSet.free()` is available only when the pool enables individual freeing.

- [x] **Improve builder validation and immutability**

  Vulkan API builders now use a uniform single-use consumption model through `SingleUseBuilder`. Terminal build
  methods consume the builder even when validation or native creation fails, fluent configuration methods reject use
  after consumption, and immutable configuration/value objects defensively copy retained arrays or collections. This
  removes ambiguous reuse cases where later builder mutation could be mistaken for affecting previously built objects.
  Native resource wrappers remain lifecycle-mutable by nature; immutability applies to builder inputs and built
  configuration/value snapshots, not native object state. Public handle accessors and operations now consistently
  reject use after the wrapper itself has been closed.

- [x] **Improve std140/std430 layout helpers**

  `ShaderStructLayout` now calculates primitive struct field offsets, array strides, struct size, and alignment for
  std140/std430. `ShaderStructWriter` writes validated scalar, vector, matrix, and array-element fields. Nested struct
  layout remains future work.

- [ ] **Add pure unit tests for GPU-independent decisions**

  Initial validation tests now exist for buffers/images/framebuffers, descriptors, push constants, vertex input, viewport state, tessellation, pipeline requirements, and shader validation. Remaining candidates include:

  - physical-device scoring
  - queue-family selection
  - surface-format selection
  - extent clamping
  - present-mode fallback
  - descriptor layout validation
  - pipeline-builder validation
  - std140/std430 layout calculation

---

## 10. First vertical-slice renderer

After the foundational fixes, implement the smallest complete Vulkan 1.2 frame path:

- [x] Create/configure swapchain correctly.
- [x] Acquire a swapchain image.
- [x] Record a primary command buffer.
- [x] Begin a classic render pass.
- [x] Clear the screen.
- [x] End the render pass.
- [x] Submit the command buffer.
- [x] Present the image.
- [x] Synchronize using semaphores and fences.
- [x] Support multiple frames in flight.
- [x] Handle swapchain recreation after resize/out-of-date results.

The initial clear-screen slice is complete. The current sprite slice additionally exercises:

- [x] Device-local vertex/index buffer upload through staging memory.
- [x] RGBA8 texture upload and transition to shader-read-only layout.
- [x] Image view and sampler creation.
- [x] Persistently mapped per-frame uniform/vertex buffers and persistent descriptor sets.
- [x] CPU-transformed sprite batching and indexed drawing.
- [x] Validation-layer-clean textured rendering and PNG capture.

This vertical slice should guide further API design instead of building unused abstractions in advance.

---

## 11. Runtime debug tooling

- [x] **Add runtime framebuffer capture**

  Swapchain color-image capture can now be requested while the application is running. Capture commands are executed
  by the render thread during a submitted frame and completed only after the frame fence has been observed.

- [x] **Add synchronized raw buffer dumping**

  Renderer buffers have stable debug names, include transfer-source usage where needed, and can be dumped to raw
  binary files plus metadata. Frame-in-flight resources are read only after the relevant frame fences complete;
  renderer-wide resources conservatively wait for all frame fences.

- [x] **Add optional loopback HTTP control transport**

  The development-only `artemis-debug-http` module exposes resource listing, renderer statistics, framebuffer capture,
  and buffer dumping through a loopback/token-protected HTTP API. HTTP threads enqueue commands only; Vulkan execution
  remains confined to the render thread. Java `ServiceLoader` discovery lets release assemblies omit the transport
  without game-code changes.

- [ ] **Add typed debug decoders and inspection tooling**

  Current buffer dumps are intentionally raw bytes. Future tooling can decode registered sprite vertices, quad indices,
  camera matrices, and other renderer layouts into CSV/JSON or a small local inspection UI without moving semantic
  knowledge into `artemis-vulkan-api`.

- [ ] **Generalize image/attachment capture**

  Current framebuffer capture means the final swapchain color attachment in common 8-bit RGBA/BGRA formats. Future
  renderer passes will need generalized image-attachment capture, explicit format conversion policy, raw pixel output,
  multisample resolve handling, and depth/stencil support where meaningful.
