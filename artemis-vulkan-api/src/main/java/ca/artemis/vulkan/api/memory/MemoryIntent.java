package ca.artemis.vulkan.api.memory;

import org.lwjgl.util.vma.Vma;

/**
 * High-level intent for a VMA allocation.
 * <p>
 * The enum keeps allocation policy explicit at the public API boundary while still allowing VulkanBuffer and
 * VulkanImage to map that policy to the corresponding VMA usage and allocation flags internally.
 */
public enum MemoryIntent {

    /** Device-local memory for resources normally written through staging or GPU operations. */
    DEVICE_LOCAL(Vma.VMA_MEMORY_USAGE_GPU_ONLY, 0),

    /** Host-visible memory optimized for sequential host writes followed by device transfer reads. */
    STAGING_UPLOAD(Vma.VMA_MEMORY_USAGE_CPU_TO_GPU, Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_SEQUENTIAL_WRITE_BIT),

    /** Host-visible memory suitable for repeated or random host writes, commonly used for per-frame data. */
    HOST_VISIBLE(Vma.VMA_MEMORY_USAGE_CPU_TO_GPU, Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT),

    /** Host-visible memory suitable for reading data written by the device. */
    HOST_READBACK(Vma.VMA_MEMORY_USAGE_GPU_TO_CPU, Vma.VMA_ALLOCATION_CREATE_HOST_ACCESS_RANDOM_BIT);

    private final int vmaUsage;
    private final int vmaAllocationFlags;

    MemoryIntent(int vmaUsage, int vmaAllocationFlags) {
        this.vmaUsage = vmaUsage;
        this.vmaAllocationFlags = vmaAllocationFlags;
    }

    public int getVmaUsage() {
        return vmaUsage;
    }

    public int getVmaAllocationFlags() {
        return vmaAllocationFlags;
    }
}
