package ca.artemis.vulkan.api.synchronization;

import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkFenceCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.context.VulkanDevice;

/**
 * Vulkan fence wrapper.
 * <p>
 * Fences created by this class start signaled so a frame loop can wait on them before their first real submission.
 * Wait operations expose explicit timeout/status behavior; indefinite waits remain available for the frame loop.
 */
public class VulkanFence extends NativeResource {
    
    private final VulkanDevice device;
    private final long handle;

    /**
     * Creates a fence in the signaled state.
     *
     * @param device logical device used for creation
     * @throws ca.artemis.vulkan.api.error.VulkanException if creation fails
     */
    public VulkanFence(VulkanDevice device) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = createHandle(device);
    }

    /**
     * Destroys the fence. The fence must not be referenced by pending queue submissions.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyFence(device.getHandle(), handle, null);
    }

    private long createHandle(VulkanDevice device) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkFenceCreateInfo pFenceCreateInfo = VkFenceCreateInfo.calloc(stack);
            pFenceCreateInfo.sType(VK11.VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
            pFenceCreateInfo.flags(VK11.VK_FENCE_CREATE_SIGNALED_BIT);

            LongBuffer pFence = stack.callocLong(1);
            int error = VK11.vkCreateFence(device.getHandle(), pFenceCreateInfo, null, pFence);
            VulkanResult.check(error, "create fence");

            return pFence.get(0);
        }
    }

    /**
     * Resets the fence to the unsignaled state.
     *
     * @param stack memory stack used for the temporary native handle array
     * @throws ca.artemis.vulkan.api.error.VulkanException if the reset fails
     */
    public void reset(MemoryStack stack) {
        requireOpen();
        int error = VK11.vkResetFences(device.getHandle(), stack.callocLong(1).put(0, handle));
        VulkanResult.check(error, "reset fence");
    }

    /**
     * Blocks until the fence becomes signaled or the timeout expires.
     *
     * @param stack memory stack used for the temporary native handle array
     * @param timeoutNanoseconds timeout in nanoseconds; use {@code ~0L} for an indefinite wait
     * @return true when the fence is signaled, false when the timeout expired
     */
    public boolean waitFor(MemoryStack stack, long timeoutNanoseconds) {
        requireOpen();
        int result = VK11.vkWaitForFences(device.getHandle(), stack.callocLong(1).put(0, handle), true, timeoutNanoseconds);
        if(result == VK11.VK_TIMEOUT) {
            return false;
        }
        VulkanResult.check(result, "wait for fence");
        return true;
    }

    /**
     * Blocks indefinitely until the fence becomes signaled.
     *
     * @param stack memory stack used for the temporary native handle array
     */
    public void waitIndefinitely(MemoryStack stack) {
        requireOpen();
        int error = VK11.vkWaitForFences(device.getHandle(), stack.callocLong(1).put(0, handle), true, ~0L);
        VulkanResult.check(error, "wait for fence");
    }

    /**
     * Returns whether the fence is currently signaled without blocking.
     *
     * @return true when signaled
     */
    public boolean isSignaled() {
        requireOpen();
        int result = VK11.vkGetFenceStatus(device.getHandle(), handle);
        if(result == VK11.VK_NOT_READY) {
            return false;
        }
        VulkanResult.check(result, "query fence status");
        return true;
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }
}