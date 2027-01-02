package ca.artemis.engine.render;

import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.ServiceLoader;
import java.util.function.Supplier;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK11;

import ca.artemis.debug.DebugCaptureFiles;
import ca.artemis.debug.DebugCommand;
import ca.artemis.debug.DebugCommandCenter;
import ca.artemis.debug.DebugControlContext;
import ca.artemis.debug.DebugControlService;
import ca.artemis.debug.DebugRenderStats;
import ca.artemis.debug.DebugRequestSnapshot;
import ca.artemis.debug.DebugResourceInfo;
import ca.artemis.engine.core.Window;
import ca.artemis.engine.render.entity.EntityRenderData;
import ca.artemis.engine.render.entity.EntityRenderer;
import ca.artemis.engine.render.scene.InstanceStreamStats;
import ca.artemis.engine.render.entity.LocalLights;
import ca.artemis.engine.render.swapchain.SwapchainRenderer;
import ca.artemis.engine.render.post.PostRenderer;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.memory.BufferReadbacks;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.engine.render.debug.GpuProfiler;

public class ArtemisRenderingEngine extends RenderingEngine {
    
    public static final int MAX_FRAMES_IN_FLIGHT = 2;

    private final VulkanContext context;
    private final Window window;

    private final EntityRenderer entityRenderer;
    private final PostRenderer postRenderer;
    private final SwapchainRenderer swapchainRenderer;
    private final GpuProfiler gpuProfiler;
    private final DebugCommandCenter debugCommandCenter = new DebugCommandCenter();
    private final DebugControlContext debugControlContext;
    private final List<DebugControlService> debugControlServices;
    private final CommandPool debugCommandPool;
    private final Path debugOutputDirectory;

    private int currentFrameIndex;
    private long renderedFrames;
    private long acquiredImages;
    private long successfulPresents;
    private long swapchainRecreations;

    private int lastWindowWidth = -1;
    private int lastWindowHeight = -1;

    public ArtemisRenderingEngine(VulkanContext context, Window window) {
        this.context = context;
        this.window = window;
        this.entityRenderer = new EntityRenderer(context, null);
        this.postRenderer = new PostRenderer(context, entityRenderer);
        this.swapchainRenderer = new SwapchainRenderer(context, postRenderer);

        this.gpuProfiler = new GpuProfiler(context.getDevice(), context.getPhysicalDevice());
        gpuProfiler.registerZone(0, "entity");
        gpuProfiler.registerZone(2, "post");
        gpuProfiler.registerZone(4, "swapchain");
        gpuProfiler.registerZone(6, "shadow");
        gpuProfiler.registerZone(8, "gbuffer");
        gpuProfiler.registerZone(10, "lighting");
        gpuProfiler.registerZone(12, "forward");

        int queueFamilyIndex = context.getPhysicalDevice().getQueueFamilies().get(0).getIndex();
        this.debugCommandPool = new CommandPool(context.getDevice(), queueFamilyIndex, VK11.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
        this.debugOutputDirectory = Path.of(System.getProperty("artemis.debug.output.dir", "target/debug-captures"))
            .toAbsolutePath()
            .normalize();
        this.debugControlContext = createDebugControlContext();
        this.debugControlServices = startDebugControlServices(debugControlContext);
        
        // Add resize listener for window resize events
        addResizeListener(context, window, this);
    }

    @Override
    public void close() throws Exception {
        closeDebugControlServices();
        debugCommandPool.close();
        gpuProfiler.close();
        swapchainRenderer.close();
        postRenderer.close();
        entityRenderer.close();
    }

    private void closeDebugControlServices() {
        for(DebugControlService service : debugControlServices) {
            service.close();
        }
    }

    private DebugControlContext createDebugControlContext() {
        return new DebugControlContext() {
            @Override
            public DebugRequestSnapshot submit(DebugCommand command) {
                return debugCommandCenter.submit(command);
            }

            @Override
            public Optional<DebugRequestSnapshot> getRequest(String id) {
                return debugCommandCenter.getRequest(id);
            }

            @Override
            public List<DebugResourceInfo> listResources() {
                return getDebugResources();
            }

            @Override
            public DebugRenderStats getRenderStats() {
                return getDebugStats();
            }

            @Override
            public Map<String, Float> getRendererParameters() {
                return postRenderer.getRuntimeParameters();
            }
        };
    }

    private static List<DebugControlService> startDebugControlServices(DebugControlContext context) {
        List<DebugControlService> startedServices = new ArrayList<>();
        for(DebugControlService service : ServiceLoader.load(DebugControlService.class)) {
            try {
                service.start(context);
                startedServices.add(service);
            } catch(RuntimeException e) {
                try {
                    service.close();
                } catch(RuntimeException closeFailure) {
                    e.addSuppressed(closeFailure);
                }
                throw e;
            }
        }
        return startedServices;
    }

    private static void addResizeListener(VulkanContext context, Window window, ArtemisRenderingEngine engine) {
        // Scripted route captures are resolution-critical validation data. Wayland compositors often
        // send one configure that letterboxes the decorative window; do not let that rewrite the
        // offscreen capture resolution halfway through a route.
        if (Boolean.getBoolean("artemis.capture")) return;
        window.addResizeListener(() -> {
            // Trigger regeneration when window is resized
            engine.regenerate();
        });
    }

    public boolean update(MemoryStack stack) {
        // Resize must happen before swapchain acquisition and before render data records
        // command buffers for the frame; doing it in render() leaves already-recorded
        // secondary buffers and the acquired image index pointing at destroyed resources.
        if (TEST_RESIZE_FRAME >= 0 && ++renderFrameCount == TEST_RESIZE_FRAME) {
            forceRegenerate = true;
            System.out.println("[test] forcing regeneration at frame " + TEST_RESIZE_FRAME);
            regenerate();
        }
        int acquireResult = swapchainRenderer.acquireNextSwapchainImage(stack, context);
        acquiredImages++;
        if(acquireResult == KHRSwapchain.VK_SUBOPTIMAL_KHR){
            regenerate();
            return false;
        }
        return true;
    }

    private boolean forceRegenerate;
    private int renderFrameCount;
    private static final int TEST_RESIZE_FRAME = Integer.getInteger("artemis.testResize", -1);

    public void render(MemoryStack stack) {
        processDebugCommand(stack);
        entityRenderer.render(stack, context);
        postRenderer.render(stack, context);
        swapchainRenderer.render(stack, context);
        present(stack);
        renderedFrames++;

        gpuProfiler.reportThrottled();

        currentFrameIndex = (currentFrameIndex + 1) % MAX_FRAMES_IN_FLIGHT;
        entityRenderer.getRenderData().setFrameIndex(currentFrameIndex);
        postRenderer.getRenderData().setFrameIndex(currentFrameIndex);
        swapchainRenderer.getRenderData().setFrameIndex(currentFrameIndex);
    }

    private void processDebugCommand(MemoryStack stack) {
        Optional<DebugCommandCenter.PendingCommand> polled = debugCommandCenter.poll();
        if(polled.isEmpty()) {
            return;
        }
        DebugCommandCenter.PendingCommand pendingCommand = polled.get();
        try {
            switch(pendingCommand.command().type()) {
                case CAPTURE_FRAMEBUFFER -> prepareFramebufferCapture(pendingCommand);
                case DUMP_BUFFER -> pendingCommand.complete(dumpDebugBuffer(
                    pendingCommand.command().resourceName().orElseThrow(), pendingCommand.command().outputName(), stack));
                case DUMP_ALL_BUFFERS -> pendingCommand.complete(dumpAllDebugBuffers(stack));
                case SET_TIME_OF_DAY -> {
                    entityRenderer.getRenderData().setTimeOfDay(pendingCommand.command().numericValue().orElseThrow());
                    pendingCommand.complete(List.of());
                }
                case SET_RENDERER_PARAMETERS -> {
                    postRenderer.setRuntimeParameters(pendingCommand.command().numericValues());
                    pendingCommand.complete(List.of());
                }
            }
        } catch(Exception e) {
            pendingCommand.fail(e.getMessage() == null ? "Debug command failed" : e.getMessage());
        }
    }

    private void prepareFramebufferCapture(DebugCommandCenter.PendingCommand pendingCommand) throws IOException {
        String generatedName = "framebuffer-frame-%06d.png".formatted(renderedFrames);
        Path output = DebugCaptureFiles.resolveOutput(debugOutputDirectory, pendingCommand.command().outputName(), generatedName);
        postRenderer.prepareFramebufferCapture(pendingCommand, output, renderedFrames, currentFrameIndex);
    }

    private List<String> dumpDebugBuffer(String resourceName, Optional<String> outputName, MemoryStack stack) throws IOException {
        DebugBufferResource resource = findDebugBufferResource(resourceName);
        byte[] bytes = BufferReadbacks.readBackBytes(context.getDevice(), context.getMemoryAllocator(),
            context.getDevice().getGraphicsQueue(), debugCommandPool, resource.buffer().get(), 0, resource.info().byteSize());
        Path output = DebugCaptureFiles.resolveOutput(debugOutputDirectory, outputName, generatedBufferFileName(resource.info()));
        Files.write(output, bytes);
        Path metadata = DebugCaptureFiles.writeBufferMetadata(output, resource.info(), renderedFrames);
        return List.of(absolutePathString(output), absolutePathString(metadata));
    }

    private List<String> dumpAllDebugBuffers(MemoryStack stack) throws IOException {
        List<String> outputFiles = new ArrayList<>();
        for(DebugBufferResource resource : getDebugBufferResources()) {
            outputFiles.addAll(dumpDebugBuffer(resource.info().name(), Optional.empty(), stack));
        }
        return outputFiles;
    }

    private DebugBufferResource findDebugBufferResource(String resourceName) {
        for(DebugBufferResource resource : getDebugBufferResources()) {
            if(resource.info().name().equals(resourceName)) {
                return resource;
            }
        }
        throw new IllegalArgumentException("Unknown debug buffer resource: " + resourceName);
    }

    private String generatedBufferFileName(DebugResourceInfo resource) {
        String safeName = resource.name().replaceAll("[^A-Za-z0-9._-]", "_");
        return safeName + "-frame-%06d.bin".formatted(renderedFrames);
    }

    private List<DebugResourceInfo> getDebugResources() {
        List<DebugResourceInfo> resources = new ArrayList<>();
        resources.add(DebugResourceInfo.framebuffer("post.framebuffer"));
        for(DebugBufferResource resource : getDebugBufferResources()) {
            resources.add(resource.info());
        }
        return resources;
    }

    /**
     * Small, intentionally curated renderer resources. Mesh and texture storage is asset-scale and is not exposed
     * through the generic buffer-dump endpoint.
     */
    private List<DebugBufferResource> getDebugBufferResources() {
        EntityRenderData entityData = entityRenderer.getRenderData();
        if(entityData == null) {
            return List.of();
        }
        List<DebugBufferResource> resources = new ArrayList<>();
        for(int frame = 0; frame < MAX_FRAMES_IN_FLIGHT; frame++) {
            final int frameIndex = frame;
            addDebugBufferResource(resources, "entity.camera[" + frame + "]", frameIndex, true,
                () -> entityData.getUniformBuffer(frameIndex), 4);
            addDebugBufferResource(resources, "entity.atmosphere[" + frame + "]", frameIndex, false,
                () -> entityData.getAtmosphere().getStateBuffer(frameIndex), 4);
            LocalLights localLights = entityData.getLocalLights();
            if(localLights != null) {
                addDebugBufferResource(resources, "entity.lights[" + frame + "]", frameIndex, true,
                    () -> localLights.getBuffer(frameIndex), 4);
            }
        }
        return resources;
    }

    private static void addDebugBufferResource(List<DebugBufferResource> resources, String name, int frameIndex,
        boolean hostVisible, Supplier<VulkanBuffer> buffer, long elementSize) {
        VulkanBuffer value = buffer.get();
        resources.add(new DebugBufferResource(
            new DebugResourceInfo(name, DebugResourceInfo.Kind.BUFFER, value.getByteSize(), elementSize,
                OptionalInt.of(frameIndex), hostVisible),
            buffer));
    }

    private DebugRenderStats getDebugStats() {
        int width = context.getSurfaceSupportDetails().getSurfaceExtent().width();
        int height = context.getSurfaceSupportDetails().getSurfaceExtent().height();
        DebugRenderStats.InstanceStreamStats visibleStream = DebugRenderStats.InstanceStreamStats.empty();
        List<DebugRenderStats.InstanceStreamStats> shadowStreams = List.of();
        EntityRenderData entityData = entityRenderer.getRenderData();
        if (entityData != null && entityData.getWorld() != null) {
            var world = entityData.getWorld();
            visibleStream = debugStreamStats(world.getVisibleInstanceStreamStats());
            int cascadeCount = Math.max(0, world.getShadowInstanceStreamCount());
            shadowStreams = new ArrayList<>(cascadeCount);
            for (int cascade = 0; cascade < cascadeCount; cascade++) {
                shadowStreams.add(debugStreamStats(world.getShadowInstanceStreamStats(cascade)));
            }
        }
        return new DebugRenderStats(renderedFrames, acquiredImages, successfulPresents, 0,
            swapchainRecreations, width, height, false, visibleStream, shadowStreams);
    }

    private static DebugRenderStats.InstanceStreamStats debugStreamStats(InstanceStreamStats stats) {
        if (stats == null) return DebugRenderStats.InstanceStreamStats.empty();
        return new DebugRenderStats.InstanceStreamStats(stats.used(), stats.capacity(), stats.overflow(), stats.saturated());
    }

    private static String absolutePathString(Path path) {
        return path.toAbsolutePath().toString();
    }

    private record DebugBufferResource(DebugResourceInfo info, Supplier<VulkanBuffer> buffer) {
    }

    private void present(MemoryStack stack) {
        int result = swapchainRenderer.present(stack, context);
        if(result == VK11.VK_SUCCESS) {
            successfulPresents++;
        }
        if (result == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR || result == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
            regenerate();
        }
    }

    private void regenerate() {
        // Check if window size has actually changed
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.callocInt(1);
            IntBuffer height = stack.callocInt(1);
            GLFW.glfwGetFramebufferSize(window.getId(), width, height);
            
            int currentWidth = width.get(0);
            int currentHeight = height.get(0);
            
            // Skip regeneration if size hasn't changed (unless forced by the resize test)
            if (!forceRegenerate && currentWidth == lastWindowWidth && currentHeight == lastWindowHeight) {
                return;
            }
            forceRegenerate = false;
            
            lastWindowWidth = currentWidth;
            lastWindowHeight = currentHeight;
        }
        
        System.out.println("Regenerating rendering resources due to resize");
        swapchainRecreations++;

        // Wait for device to be idle before recreation
        VK11.vkDeviceWaitIdle(context.getDevice().getHandle());

        // Wait for window to have valid dimensions
        waitForValidWindowSize(window);

        // Update surface support details with new window size
        context.updateSurfaceSupportDetails(window.getId());
        
        // Regenerate all rendering components
        try {
            entityRenderer.regenerate();
            postRenderer.regenerate();
            swapchainRenderer.regenerate();
            System.out.println("Successfully regenerated rendering resources");
        } catch (Exception e) {
            System.err.println("Failed to regenerate rendering resources: " + e.getMessage());
            throw new RuntimeException("Resize regeneration failed", e);
        }
    }

    private void waitForValidWindowSize(Window window) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.callocInt(1);
            IntBuffer height = stack.callocInt(1);
            
            // Keep checking until window has valid (non-zero) dimensions
            while (!window.isCloseRequested()) {
                width.clear();
                height.clear();
                GLFW.glfwGetFramebufferSize(window.getId(), width, height);
                
                // If dimensions are valid, break out of loop
                if (width.get(0) > 0 && height.get(0) > 0) {
                    break;
                }
                
                // Wait for window events and check again
                GLFW.glfwWaitEvents();
            }
        }
    }

    public VulkanContext getContext() {
        return context;
    }

    public EntityRenderer getEntityRenderer() {
        return entityRenderer;
    }

    public PostRenderer getPostRenderer() {
        return postRenderer;
    }


    public SwapchainRenderer getSwapchainRenderer() {
        return swapchainRenderer;
    }
    
}
