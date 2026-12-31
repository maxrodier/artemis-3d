package ca.artemis.vulkan.api.commands;

import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.context.VulkanDevice;

/**
 * Vulkan command-pool wrapper.
 * <p>
 * Vulkan command pools are externally synchronized objects. This implementation uses an explicit thread-confined
 * ownership model: the thread that creates the pool owns it, and allocation, recording, reset, and destruction are
 * rejected on other threads. Create additional pools rather than sharing one pool across recording threads.
 */
public class CommandPool extends NativeResource {

    private final VulkanDevice device;
    private final long ownerThreadId;
    private final long handle;

    /**
     * Creates a command pool for one queue family.
     *
     * @param device logical device used for creation
     * @param queueFamilyIndex queue family whose command types may be allocated
     * @param flags Vulkan command-pool creation flags
     * @throws ca.artemis.vulkan.api.error.VulkanException if creation fails
     */
    public CommandPool(VulkanDevice device, int queueFamilyIndex, int flags) {
        this.device = Objects.requireNonNull(device, "device");
        this.ownerThreadId = Thread.currentThread().threadId();
        this.handle = createHandle(device, queueFamilyIndex, flags);
    }

    /**
     * Destroys the command pool and invalidates command buffers allocated from it.
     * <p>
     * Command buffers allocated from the pool should be explicitly closed before the pool. They must not be pending
     * execution when the pool is closed.
     */
    @Override
    protected void closeResource() {
        validateOwnerThread();
        VK11.vkDestroyCommandPool(device.getHandle(), handle, null);
    }

    /**
     * Validates that the current thread is the thread-confined owner of this pool.
     *
     * @throws IllegalStateException if accessed from another thread
     */
    public void validateOwnerThread() {
        requireOpen();
        if(Thread.currentThread().threadId() != ownerThreadId) {
            throw new IllegalStateException("Command pool must be used only on the thread that created it");
        }
    }

    private static long createHandle(VulkanDevice device, int queueFamilyIndex, int flags) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo comandPoolInfo = VkCommandPoolCreateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                .queueFamilyIndex(queueFamilyIndex)
                .flags(flags);

            LongBuffer pCommandPool = stack.callocLong(1);
            int error = VK11.vkCreateCommandPool(device.getHandle(), comandPoolInfo, null, pCommandPool);
            VulkanResult.check(error, "create command pool");

            return pCommandPool.get(0);
        }
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }
}