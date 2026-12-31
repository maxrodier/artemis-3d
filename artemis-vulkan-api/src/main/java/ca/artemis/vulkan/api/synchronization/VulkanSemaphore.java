package ca.artemis.vulkan.api.synchronization;

import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.context.VulkanDevice;

/**
 * Vulkan binary semaphore wrapper used for queue-order synchronization.
 * <p>
 * Semaphores cannot be waited on or reset from the host; their lifecycle and reuse must follow Vulkan submission
 * ordering rules.
 */
public class VulkanSemaphore extends NativeResource {
    
    private final VulkanDevice device;
    private final long handle;

    /**
     * Creates a binary semaphore.
     *
     * @param device logical device used for creation
     * @throws ca.artemis.vulkan.api.error.VulkanException if creation fails
     */
    public VulkanSemaphore(VulkanDevice device) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = createHandle(device);
    }

    /**
     * Destroys the semaphore. It must not be referenced by pending queue operations.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroySemaphore(device.getHandle(), handle, null);
    }

    private long createHandle(VulkanDevice device) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreCreateInfo pSemaphoreCreateInfo = VkSemaphoreCreateInfo.calloc(stack)
	            .sType(VK11.VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO)
                .flags(0);
                
            LongBuffer pSemaphore = stack.callocLong(1);
            int error = VK11.vkCreateSemaphore(device.getHandle(), pSemaphoreCreateInfo, null, pSemaphore);
            VulkanResult.check(error, "create semaphore");

            return pSemaphore.get(0);
        }
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }
}
