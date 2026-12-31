package ca.artemis.vulkan.api.memory;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkBufferCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.memory.layout.GpuWritable;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Vulkan buffer and its VMA allocation.
 * <p>
 * The wrapper is deliberately low-level: it owns the buffer/allocation pair and exposes explicit mapping and
 * invalidation operations, but it does not impose a staging or visibility policy. Destroy the buffer before destroying
 * the allocator that created it. Mapped pointers must not be retained after unmapping or destruction.
 */
public class VulkanBuffer extends NativeResource {

    private final VulkanMemoryAllocator allocator;
    private final long handle;
    private final long allocationHandle;
    private final long length;
    private final long size;
    private final long byteSize;
    private final int bufferUsage;
    private final MemoryIntent memoryIntent;
    private int activeMapCount;
    private boolean persistentlyMapped;
    private ByteBuffer mappedView;

    private VulkanBuffer(VulkanMemoryAllocator allocator, long handle, long allocationHandle, long length, long size, long byteSize,
        int bufferUsage, MemoryIntent memoryIntent) {
        this.allocator = Objects.requireNonNull(allocator, "allocator");
        this.handle = handle;
        this.allocationHandle = allocationHandle;
        this.length = length;
        this.size = size;
        this.byteSize = byteSize;
        this.bufferUsage = bufferUsage;
        this.memoryIntent = Objects.requireNonNull(memoryIntent, "memoryIntent");
    }

    /**
     * Destroys the buffer and its allocation.
     * <p>
     * Closing is idempotent. The buffer must not be used by pending GPU work and must be closed before its allocator.
     */
    @Override
    protected void closeResource() {
        if(activeMapCount > 0) {
            Vma.vmaUnmapMemory(allocator.getHandle(), allocationHandle);
            activeMapCount = 0;
            persistentlyMapped = false;
            mappedView = null;
        }
        Vma.vmaDestroyBuffer(allocator.getHandle(), handle, allocationHandle);
    }

    /**
     * Maps the complete allocation into host memory.
     * <p>
     * The allocation must have been created with host-accessible memory usage. The returned buffer is valid only until
     * {@link #unmap()} or {@link #close()} is called.
     *
     * @return a byte-buffer view of the mapped allocation
     * @throws IllegalStateException if the allocation is too large to expose as one Java byte buffer
     * @throws ca.artemis.vulkan.api.error.VulkanException if VMA cannot map the allocation
     */
    public ByteBuffer map() {
        requireOpen();
        validateHostAccessible();
        if(byteSize > Integer.MAX_VALUE) {
            throw new IllegalStateException("Buffer allocations larger than 2 GiB cannot be mapped as one ByteBuffer");
        }
        if(activeMapCount == 0) {
            try(MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer ppData = stack.callocPointer(1);
                VulkanResult.check(Vma.vmaMapMemory(allocator.getHandle(), allocationHandle, ppData), "map Vulkan buffer memory");
                mappedView = MemoryUtil.memByteBuffer(ppData.get(0), (int)byteSize);
            }
        }
        activeMapCount++;
        return duplicateMappedView();
    }

    /**
     * Keeps the allocation mapped until {@link #unmapPersistently()} or {@link #close()}.
     * <p>
     * Repeated calls return independent {@link ByteBuffer} views over the same mapped memory. The caller is still
     * responsible for flushing written ranges when the allocation uses non-coherent memory.
     *
     * @return a persistent byte-buffer view of the mapped allocation
     */
    public ByteBuffer mapPersistently() {
        requireOpen();
        if(!persistentlyMapped) {
            map();
            persistentlyMapped = true;
        }
        return duplicateMappedView();
    }

    private ByteBuffer duplicateMappedView() {
        return duplicatePreservingOrder(mappedView);
    }

    static ByteBuffer duplicatePreservingOrder(ByteBuffer buffer) {
        return buffer.duplicate().order(buffer.order());
    }

    /**
     * Releases the persistent mapping established by {@link #mapPersistently()}.
     */
    public void unmapPersistently() {
        requireOpen();
        if(!persistentlyMapped) {
            throw new IllegalStateException("Buffer is not persistently mapped");
        }
        persistentlyMapped = false;
        unmap();
    }

    /**
     * Unmaps an allocation previously mapped with {@link #map()}.
     */
    public void unmap() {
        requireOpen();
        if(activeMapCount <= 0) {
            throw new IllegalStateException("Buffer is not currently mapped");
        }
        activeMapCount--;
        if(activeMapCount == 0) {
            Vma.vmaUnmapMemory(allocator.getHandle(), allocationHandle);
            mappedView = null;
            persistentlyMapped = false;
        }
    }

    /**
     * Flushes host-visible allocation memory after host writes and before device reads.
     * <p>
     * This is a no-op for coherent memory types, but is required for correct device visibility when non-coherent
     * memory is used.
     *
     * @param offset byte offset relative to the allocation
     * @param length number of bytes to flush
     */
    public void flush(long offset, long length) {
        requireOpen();
        if(offset < 0 || length < 0 || length > byteSize - offset) {
            throw new IllegalArgumentException("Flush range must be inside the buffer allocation");
        }
        Vma.vmaFlushAllocation(allocator.getHandle(), allocationHandle, offset, length);
    }

    /**
     * Invalidates host-visible allocation memory before reading data written by the device.
     * <p>
     * This is a no-op for coherent memory types, but is required for correct reads from non-coherent memory.
     *
     * @param offset byte offset relative to the allocation
     * @param length number of bytes to invalidate
     */
    public void invalidate(long offset, long length) {
        requireOpen();
        if(offset < 0 || length < 0 || length > byteSize - offset) {
            throw new IllegalArgumentException("Invalidation range must be inside the buffer allocation");
        }
        Vma.vmaInvalidateAllocation(allocator.getHandle(), allocationHandle, offset, length);
    }


    /**
     * Writes bytes into the buffer through a temporary mapping and flushes the written range.
     *
     * @param offset byte offset within the buffer
     * @param source source bytes; the remaining bytes are copied without advancing the source position
     */
    public void write(long offset, ByteBuffer source) {
        requireOpen();
        Objects.requireNonNull(source, "source");
        int bytes = source.remaining();
        validateWriteRange(offset, bytes);
        ByteBuffer mapped = map();
        try {
            ByteBuffer sourceSlice = source.slice();
            ByteBuffer target = mapped.duplicate();
            target.position((int)offset);
            target.limit((int)(offset + bytes));
            target.put(sourceSlice);
            flush(offset, bytes);
        } finally {
            unmap();
        }
    }

    /**
     * Writes one structured GPU value through a temporary mapping and flushes its byte range.
     *
     * @param offset byte offset within the buffer
     * @param value structured value to write
     */
    public void write(long offset, GpuWritable value) {
        requireOpen();
        Objects.requireNonNull(value, "value");
        validateWriteRange(offset, value.byteSize());
        ByteBuffer mapped = map();
        try {
            value.write(mapped, (int)offset);
            flush(offset, value.byteSize());
        } finally {
            unmap();
        }
    }

    private void validateWriteRange(long offset, long bytes) {
        if(offset < 0 || bytes < 0 || bytes > byteSize - offset) {
            throw new IllegalArgumentException("Write range must be inside the buffer allocation");
        }
        if(bytes > Integer.MAX_VALUE - offset) {
            throw new IllegalArgumentException("Writes larger than 2 GiB are not supported by this mapping helper");
        }
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    public long getAllocationHandle() {
        requireOpen();
        return allocationHandle;
    }

    public long getLength() {
        requireOpen();
        return length;
    }

    public long getSize() {
        requireOpen();
        return size;
    }

    public long getByteSize() {
        requireOpen();
        return byteSize;
    }

    public int getBufferUsage() {
        requireOpen();
        return bufferUsage;
    }

    public MemoryIntent getMemoryIntent() {
        requireOpen();
        return memoryIntent;
    }

    public boolean isPersistentlyMapped() {
        requireOpen();
        return persistentlyMapped;
    }

    private void validateHostAccessible() {
        if(memoryIntent == MemoryIntent.DEVICE_LOCAL) {
            throw new IllegalStateException("Device-local buffer memory cannot be host-mapped");
        }
    }

    /**
     * Builder for a Vulkan buffer backed by one VMA allocation.
     * <p>
     * The allocated byte size is {@code length * size} and is checked for 64-bit overflow.
     */
    public static class Builder extends SingleUseBuilder {

        private long size;
        private long length;
        private int bufferUsage;
        private MemoryIntent memoryIntent;

        /**
         * Creates the buffer after validating size, usage, and memory intent.
         *
         * @param allocator VMA allocator used for creation
         * @return the constructed buffer wrapper
         * @throws IllegalStateException if required builder state is missing or the byte size overflows
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public VulkanBuffer build(VulkanMemoryAllocator allocator) {
            consume();
            validate();
            Objects.requireNonNull(allocator, "allocator");

            long byteSize;
            try {
                byteSize = Math.multiplyExact(length, size);
            } catch(ArithmeticException e) {
                throw new IllegalStateException("Buffer length and size overflow a 64-bit byte size", e);
            }

            try(MemoryStack stack = MemoryStack.stackPush()) {
                VkBufferCreateInfo pBufferCreateInfo = VkBufferCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(byteSize)
                    .usage(bufferUsage);

                VmaAllocationCreateInfo pAllocationCreateInfo = VmaAllocationCreateInfo.calloc(stack)
                    .usage(memoryIntent.getVmaUsage())
                    .flags(memoryIntent.getVmaAllocationFlags());

                LongBuffer pBuffer = stack.callocLong(1);
                PointerBuffer pAllocation = stack.callocPointer(1);
                int result = Vma.vmaCreateBuffer(allocator.getHandle(), pBufferCreateInfo, pAllocationCreateInfo, pBuffer, pAllocation, null);
                VulkanResult.check(result, "create Vulkan buffer");

                return new VulkanBuffer(allocator, pBuffer.get(0), pAllocation.get(0), length, size, byteSize, bufferUsage, memoryIntent);
            }
        }

        private void validate() {
            if(length <= 0) {
                throw new IllegalStateException("Buffer length must be positive");
            }
            if(size <= 0) {
                throw new IllegalStateException("Buffer element size must be positive");
            }
            if(bufferUsage == 0) {
                throw new IllegalStateException("Buffer usage must be set");
            }
            if(memoryIntent == null) {
                throw new IllegalStateException("Buffer memory intent must be set");
            }
        }

        public Builder setSize(long size) {
            validateNotConsumed();
            if(size <= 0) {
                throw new IllegalArgumentException("Buffer element size must be positive");
            }
            this.size = size;
            return this;
        }

        public Builder setLength(long length) {
            validateNotConsumed();
            if(length <= 0) {
                throw new IllegalArgumentException("Buffer length must be positive");
            }
            this.length = length;
            return this;
        }

        public Builder setBufferUsage(int bufferUsage) {
            validateNotConsumed();
            if(bufferUsage == 0) {
                throw new IllegalArgumentException("Buffer usage must not be zero");
            }
            this.bufferUsage = bufferUsage;
            return this;
        }

        /**
         * Sets the high-level allocation intent.
         *
         * @param memoryIntent intended host/device memory behavior
         * @return this builder
         */
        public Builder setMemoryIntent(MemoryIntent memoryIntent) {
            validateNotConsumed();
            this.memoryIntent = Objects.requireNonNull(memoryIntent, "memoryIntent");
            return this;
        }
    }
}
