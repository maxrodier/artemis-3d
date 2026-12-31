package ca.artemis.vulkan.api.memory;

import java.nio.ByteBuffer;
import java.util.Objects;

import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkQueue;

import ca.artemis.vulkan.api.commands.CommandBufferUtils;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;

/**
 * Device-to-host buffer readback helpers.
 * <p>
 * These helpers use synchronous one-time copy commands and are intended for initialization-time validation or explicit
 * debug operations, not per-frame streaming. The caller remains responsible for choosing a point at which the source
 * buffer contents are stable and for externally synchronizing queue access.
 */
public final class BufferReadbacks {

    private BufferReadbacks() {
    }

    /**
     * Copies part of a source buffer into temporary host-readback memory and returns its bytes.
     *
     * @param device logical device used for copy commands
     * @param allocator memory allocator
     * @param queue transfer-capable queue
     * @param commandPool command pool compatible with the queue family
     * @param source source buffer created with {@code VK_BUFFER_USAGE_TRANSFER_SRC_BIT}
     * @param offset byte offset within the source buffer
     * @param length number of bytes to read
     * @return copied bytes in source memory order
     */
    public static byte[] readBackBytes(
        VulkanDevice device,
        VulkanMemoryAllocator allocator,
        VkQueue queue,
        CommandPool commandPool,
        VulkanBuffer source,
        long offset,
        long length
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(allocator, "allocator");
        validateReadBack(source, offset, length);

        VulkanBuffer readback = new VulkanBuffer.Builder()
            .setLength(length)
            .setSize(1)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.HOST_READBACK)
            .build(allocator);
        try {
            CommandBufferUtils.executeOneTimeCommands(device, queue, commandPool, (commandBuffer, stack) -> {
                VkBufferMemoryBarrier.Buffer barriers = VkBufferMemoryBarrier.calloc(1, stack);
                barriers.get(0)
                    .sType(VK11.VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK11.VK_ACCESS_MEMORY_READ_BIT | VK11.VK_ACCESS_MEMORY_WRITE_BIT)
                    .dstAccessMask(VK11.VK_ACCESS_TRANSFER_READ_BIT)
                    .srcQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
                    .buffer(source.getHandle())
                    .offset(offset)
                    .size(length);
                commandBuffer.pipelineBarrierCmd(
                    VK11.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    VK11.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    barriers,
                    null
                );

                VkBufferCopy.Buffer regions = VkBufferCopy.calloc(1, stack);
                regions.get(0)
                    .srcOffset(offset)
                    .dstOffset(0)
                    .size(length);
                commandBuffer.copyBufferCmd(source, readback, regions);
            });

            readback.invalidate(0, length);
            ByteBuffer mapped = readback.map();
            try {
                byte[] bytes = new byte[(int)length];
                mapped.get(bytes);
                return bytes;
            } finally {
                readback.unmap();
            }
        } finally {
            readback.close();
        }
    }

    private static void validateReadBack(VulkanBuffer source, long offset, long length) {
        if(offset < 0 || length <= 0 || length > source.getByteSize() - offset) {
            throw new IllegalArgumentException("Readback range must be inside the source buffer allocation");
        }
        if(length > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Readbacks larger than 2 GiB are not supported by this helper");
        }
        if((source.getBufferUsage() & VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT) == 0) {
            throw new IllegalArgumentException("Source buffer was not created with VK_BUFFER_USAGE_TRANSFER_SRC_BIT");
        }
    }
}
