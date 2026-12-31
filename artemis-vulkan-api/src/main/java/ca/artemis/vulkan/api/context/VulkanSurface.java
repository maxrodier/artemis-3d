package ca.artemis.vulkan.api.context;

import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK11;


import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;

/**
 * Window-system presentation surface owned by a Vulkan instance.
 */
public class VulkanSurface extends NativeResource {

    private final VulkanInstance instance;
    private final long handle;

    /**
     * Creates a Vulkan surface for a GLFW window.
     *
     * @param instance instance that will own the surface
     * @param windowHandle native GLFW window handle
     * @throws ca.artemis.vulkan.api.error.VulkanException if surface creation fails
     */
    public VulkanSurface(VulkanInstance instance, long windowHandle) {
        this.instance = Objects.requireNonNull(instance, "instance");
        this.handle = createHandle(instance, windowHandle);
    }

    /**
     * Destroys the surface. Swapchains and surface-dependent resources must be closed first.
     */
    @Override
    protected void closeResource() {
        KHRSurface.vkDestroySurfaceKHR(instance.getHandle(), handle, null);
    }

    private long createHandle(VulkanInstance instance, long windowHandle) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pSurface = stack.callocLong(1);
            int result = GLFWVulkan.glfwCreateWindowSurface(instance.getHandle(), windowHandle, null, pSurface);
            VulkanResult.check(result, "create window surface");
            return pSurface.get(0);
        }
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }
}