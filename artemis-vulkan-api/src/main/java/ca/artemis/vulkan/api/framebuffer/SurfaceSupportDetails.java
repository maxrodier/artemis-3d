package ca.artemis.vulkan.api.framebuffer;

import java.nio.IntBuffer;

import org.lwjgl.glfw.GLFW;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSurfaceFormatKHR;

import ca.artemis.vulkan.api.context.VulkanPhysicalDevice;
import ca.artemis.vulkan.api.context.VulkanSurface;
import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.selector.PresentModeSelector;
import ca.artemis.vulkan.api.selector.SurfaceExtentSelector;
import ca.artemis.vulkan.api.selector.SurfaceFormatSelector;
import ca.artemis.vulkan.api.selector.SurfaceFormatSelector.SurfaceFormat;

/**
 * Queried snapshot of a surface's capabilities, format, extent, and selected present mode.
 * <p>
 * This object owns native memory containing surface capabilities and the selected format. It must be destroyed when
 * replaced or when the owning Vulkan context is shut down. The snapshot is immutable; call sites needing updated data
 * must create a new instance.
 */
public class SurfaceSupportDetails extends NativeResource {

    private final VkSurfaceFormatKHR.Buffer surfaceFormats;
    private final IntBuffer surfacePresentModes;

    private final VkSurfaceCapabilitiesKHR surfaceCapabilities;
    private final SurfaceFormat surfaceFormat;
    private final VkExtent2D surfaceExtent;
    private final int surfacePresentMode;

    /**
     * Queries surface support and chooses the surface format, extent, and present mode.
     *
     * @param physicalDevice physical device queried for surface support
     * @param surface surface whose capabilities are queried
     * @param windowHandle GLFW window used when the framebuffer extent is required
     * @throws IllegalStateException if the surface reports no formats or present modes
     * @throws ca.artemis.vulkan.api.error.VulkanException if a surface query fails
     */
    public SurfaceSupportDetails(VulkanPhysicalDevice physicalDevice, VulkanSurface surface, long windowHandle) {
        this(physicalDevice, surface, windowHandle, KHRSurface.VK_PRESENT_MODE_FIFO_KHR);
    }

    /**
     * Queries surface support and chooses the surface format, extent, and present mode.
     *
     * @param physicalDevice physical device queried for surface support
     * @param surface surface whose capabilities are queried
     * @param windowHandle GLFW window used when the framebuffer extent is required
     * @param preferredPresentMode preferred present mode; FIFO is used when the preference is unsupported
     * @throws IllegalStateException if the surface reports no formats or present modes
     * @throws ca.artemis.vulkan.api.error.VulkanException if a surface query fails
     */
    public SurfaceSupportDetails(VulkanPhysicalDevice physicalDevice, VulkanSurface surface, long windowHandle, int preferredPresentMode) {
        VkSurfaceFormatKHR.Buffer fetchedFormats = null;
        IntBuffer fetchedPresentModes = null;
        VkSurfaceCapabilitiesKHR fetchedCapabilities = null;
        SurfaceFormat chosenFormat = null;
        VkExtent2D chosenExtent = null;
        try {
            fetchedFormats = fetchSurfaceFormats(physicalDevice, surface);
            fetchedPresentModes = fetchSurfacePresentModes(physicalDevice, surface);
            fetchedCapabilities = fetchSurfaceCapabilities(physicalDevice, surface);
            chosenFormat = SurfaceFormatSelector.select(toSurfaceFormats(fetchedFormats));
            chosenExtent = chooseSurfaceExtent(windowHandle, fetchedCapabilities);

            this.surfaceFormats = fetchedFormats;
            this.surfacePresentModes = fetchedPresentModes;
            this.surfaceCapabilities = fetchedCapabilities;
            this.surfaceFormat = chosenFormat;
            this.surfaceExtent = chosenExtent;
            this.surfacePresentMode = PresentModeSelector.select(toPresentModes(fetchedPresentModes), preferredPresentMode);
        } catch(RuntimeException | Error e) {
            if(chosenExtent != null) {
                chosenExtent.free();
            }
            if(fetchedCapabilities != null) {
                fetchedCapabilities.free();
            }
            if(fetchedPresentModes != null) {
                MemoryUtil.memFree(fetchedPresentModes);
            }
            if(fetchedFormats != null) {
                fetchedFormats.free();
            }
            throw e;
        }
    }

    /**
     * Frees native memory owned by this query snapshot.
     */
    @Override
    protected void closeResource() {
        surfaceExtent.free();
        surfaceCapabilities.free();

        MemoryUtil.memFree(surfacePresentModes);
        surfaceFormats.free();
    }

    public VkSurfaceCapabilitiesKHR getSurfaceCapabilities() {
        requireOpen();
        return surfaceCapabilities;
    }

    public SurfaceFormat getSurfaceFormat() {
        requireOpen();
        return surfaceFormat;
    }

    public VkExtent2D getSurfaceExtent() {
        requireOpen();
        return surfaceExtent;
    }

    public int getSurfacePresentMode() {
        requireOpen();
        return surfacePresentMode;
    }

    /**
     * Returns whether the queried surface supports a present mode.
     *
     * @param presentMode Vulkan present mode
     * @return true when the mode was reported by the surface query
     */
    public boolean supportsPresentMode(int presentMode) {
        requireOpen();
        for(int i = 0; i < surfacePresentModes.limit(); i++) {
            if(surfacePresentModes.get(i) == presentMode) {
                return true;
            }
        }
        return false;
    }

    private static VkSurfaceCapabilitiesKHR fetchSurfaceCapabilities(VulkanPhysicalDevice physicalDevice, VulkanSurface surface) {
        VkSurfaceCapabilitiesKHR surfaceCapabilities = VkSurfaceCapabilitiesKHR.calloc();
        int result = KHRSurface.vkGetPhysicalDeviceSurfaceCapabilitiesKHR(physicalDevice.getHandle(), surface.getHandle(), surfaceCapabilities);
        if(result != VK11.VK_SUCCESS) {
            surfaceCapabilities.free();
        }
        VulkanResult.check(result, "fetch surface capabilities");
        return surfaceCapabilities;
    }

    private static SurfaceFormat[] toSurfaceFormats(VkSurfaceFormatKHR.Buffer formats) {
        SurfaceFormat[] result = new SurfaceFormat[formats.limit()];
        for(int i = 0; i < result.length; i++) {
            result[i] = new SurfaceFormat(formats.get(i).format(), formats.get(i).colorSpace());
        }
        return result;
    }

    private static int[] toPresentModes(IntBuffer presentModes) {
        int[] result = new int[presentModes.limit()];
        for(int i = 0; i < result.length; i++) {
            result[i] = presentModes.get(i);
        }
        return result;
    }

    private static VkExtent2D chooseSurfaceExtent(long window, VkSurfaceCapabilitiesKHR surfaceCapabilities) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer width = stack.callocInt(1);
            IntBuffer height = stack.callocInt(1);
            GLFW.glfwGetFramebufferSize(window, width, height);
            int[] extent = SurfaceExtentSelector.select(
                surfaceCapabilities.currentExtent().width(),
                surfaceCapabilities.currentExtent().height(),
                width.get(0),
                height.get(0),
                surfaceCapabilities.minImageExtent().width(),
                surfaceCapabilities.minImageExtent().height(),
                surfaceCapabilities.maxImageExtent().width(),
                surfaceCapabilities.maxImageExtent().height()
            );
            return VkExtent2D.calloc().set(extent[0], extent[1]);
        }
    }

    private static VkSurfaceFormatKHR.Buffer fetchSurfaceFormats(VulkanPhysicalDevice physicalDevice, VulkanSurface surface) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pSurfaceFormatCount = stack.callocInt(1);
            VulkanResult.check(
                KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(physicalDevice.getHandle(), surface.getHandle(), pSurfaceFormatCount, null),
                "count surface formats"
            );
            if(pSurfaceFormatCount.get(0) == 0) {
                throw new IllegalStateException("Vulkan surface reports no supported formats");
            }

            VkSurfaceFormatKHR.Buffer surfaceFormats = VkSurfaceFormatKHR.calloc(pSurfaceFormatCount.get(0));
            int result = KHRSurface.vkGetPhysicalDeviceSurfaceFormatsKHR(physicalDevice.getHandle(), surface.getHandle(), pSurfaceFormatCount, surfaceFormats);
            if(result != VK11.VK_SUCCESS) {
                surfaceFormats.free();
            }
            VulkanResult.check(result, "fetch surface formats");
            return surfaceFormats;
        }
    }

    private static IntBuffer fetchSurfacePresentModes(VulkanPhysicalDevice physicalDevice, VulkanSurface surface) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pSurfacePresentModesCount = stack.callocInt(1);
            VulkanResult.check(
                KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(physicalDevice.getHandle(), surface.getHandle(), pSurfacePresentModesCount, null),
                "count surface present modes"
            );
            if(pSurfacePresentModesCount.get(0) == 0) {
                throw new IllegalStateException("Vulkan surface reports no supported present modes");
            }

            IntBuffer surfacePresentModes = MemoryUtil.memCallocInt(pSurfacePresentModesCount.get(0));
            int result = KHRSurface.vkGetPhysicalDeviceSurfacePresentModesKHR(physicalDevice.getHandle(), surface.getHandle(), pSurfacePresentModesCount, surfacePresentModes);
            if(result != VK11.VK_SUCCESS) {
                MemoryUtil.memFree(surfacePresentModes);
            }
            VulkanResult.check(result, "fetch surface present modes");
            return surfacePresentModes;
        }
    }


}
