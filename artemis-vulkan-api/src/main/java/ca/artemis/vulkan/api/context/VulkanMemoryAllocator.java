package ca.artemis.vulkan.api.context;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocatorCreateInfo;
import org.lwjgl.util.vma.VmaTotalStatistics;
import org.lwjgl.util.vma.VmaVulkanFunctions;
import org.lwjgl.vulkan.VK12;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;

/**
 * Owner of the VMA allocator used for buffer and image memory allocation.
 * <p>
 * The allocator is destroyed with {@link #close()} after all allocations created through it have been released.
 */
public class VulkanMemoryAllocator extends NativeResource {

    private final long handle;

    /**
     * Creates a VMA allocator for the supplied device.
     *
     * @param instance Vulkan instance associated with the device
     * @param physicalDevice physical device backing the allocator
     * @param device logical device used for memory operations
     * @throws ca.artemis.vulkan.api.error.VulkanException if allocator creation fails
     */
    public VulkanMemoryAllocator(VulkanInstance instance, VulkanPhysicalDevice physicalDevice, VulkanDevice device) {
        this.handle = createHandle(instance, physicalDevice, device);
    }

    /**
     * Destroys the allocator. All buffers and images allocated through it must be destroyed first.
     * <p>
     * If live VMA allocations remain, a diagnostic is emitted before native destruction so shutdown-time memory leaks
     * are visible even when no validation layer is active.
     */
    @Override
    protected void closeResource() {
        reportLiveAllocations();
        Vma.vmaDestroyAllocator(handle);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    /**
     * Returns a point-in-time snapshot of total VMA memory use.
     * <p>
     * This is a lightweight diagnostic query, not a synchronization or lifetime mechanism.
     *
     * @param label diagnostic label included in the formatted line
     * @return formatted allocation statistics
     */
    public String formatStatistics(String label) {
        requireOpen();
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VmaTotalStatistics statistics = VmaTotalStatistics.calloc(stack);
            Vma.vmaCalculateStatistics(handle, statistics);
            var total = statistics.total().statistics();
            return String.format(
                "[vulkan memory] %s: allocations=%d bytes=%d blocks=%d blockBytes=%d",
                label,
                total.allocationCount(),
                total.allocationBytes(),
                total.blockCount(),
                total.blockBytes()
            );
        }
    }

    private void reportLiveAllocations() {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VmaTotalStatistics statistics = VmaTotalStatistics.calloc(stack);
            Vma.vmaCalculateStatistics(handle, statistics);
            int allocationCount = statistics.total().statistics().allocationCount();
            if(allocationCount != 0) {
                System.err.printf(
                    "[vulkan memory] warning: destroying VMA allocator with %d live allocations using %d bytes%n",
                    allocationCount,
                    statistics.total().statistics().allocationBytes()
                );
            }
        }
    }

    private long createHandle(VulkanInstance instance, VulkanPhysicalDevice physicalDevice, VulkanDevice device) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VmaVulkanFunctions pVulkanFunctions = VmaVulkanFunctions.calloc(stack)
                .set(instance.getHandle(), device.getHandle());

            VmaAllocatorCreateInfo pCreateInfo = VmaAllocatorCreateInfo.calloc(stack)
                .physicalDevice(physicalDevice.getHandle())
                .device(device.getHandle())
                .pVulkanFunctions(pVulkanFunctions)
                .instance(instance.getHandle())
                .vulkanApiVersion(VK12.VK_API_VERSION_1_2);

            PointerBuffer pAllocator = stack.callocPointer(1);
            int result = Vma.vmaCreateAllocator(pCreateInfo, pAllocator);
            VulkanResult.check(result, "create Vulkan memory allocator");
            return pAllocator.get(0);
        }
    }
}
