package ca.artemis.engine.render;

import java.nio.IntBuffer;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.core.Window;
import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.engine.render.entity.EntityRenderer;
import ca.artemis.engine.render.swapchain.SwapchainRenderer;
import ca.artemis.engine.render.post.PostRenderer;
import ca.artemis.engine.vulkan.api.context.VulkanContext;
import ca.artemis.engine.vulkan.api.debug.GpuProfiler;

public class ArtemisRenderingEngine extends RenderingEngine {
    
    public static final int MAX_FRAMES_IN_FLIGHT = 2;

    private final VulkanContext context;
    private final Window window;

    private final EntityRenderer entityRenderer;
    private final PostRenderer postRenderer;
    private final SwapchainRenderer swapchainRenderer;
    private final GpuProfiler gpuProfiler;

    private int currentFrameIndex;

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
        
        // Add resize listener for window resize events
        addResizeListener(context, window, this);
    }

    @Override
    public void close() throws Exception {
        gpuProfiler.close();
        swapchainRenderer.close();
        postRenderer.close();
        entityRenderer.close();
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
        if(swapchainRenderer.acquireNextSwapchainImage(stack, context) == KHRSwapchain.VK_SUBOPTIMAL_KHR){
            regenerate();
            return false;
        }
        return true;
    }

    private boolean forceRegenerate;
    private int renderFrameCount;
    private static final int TEST_RESIZE_FRAME = Integer.getInteger("artemis.testResize", -1);

    public void render(MemoryStack stack) {
        entityRenderer.render(stack, context);
        postRenderer.render(stack, context);
        swapchainRenderer.render(stack, context);
        present(stack);

        gpuProfiler.reportThrottled();

        currentFrameIndex = (currentFrameIndex + 1) % MAX_FRAMES_IN_FLIGHT;
        entityRenderer.getRenderData().setFrameIndex(currentFrameIndex);
        postRenderer.getRenderData().setFrameIndex(currentFrameIndex);
        swapchainRenderer.getRenderData().setFrameIndex(currentFrameIndex);
    }

    private void present(MemoryStack stack) {
        int result = swapchainRenderer.present(stack, context);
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

        // Wait for device to be idle before recreation
        VK11.vkDeviceWaitIdle(context.getDevice().getHandle());

        // Wait for window to have valid dimensions
        waitForValidWindowSize(window);

        // Update surface support details with new window size
        context.updateSurfaceSupportDetails(window);
        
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
