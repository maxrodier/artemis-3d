package ca.artemis.vulkan.api.memory;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkQueue;

import ca.artemis.vulkan.api.commands.CommandBufferUtils;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;

/**
 * Initialization-oriented host-to-device buffer upload helpers.
 * <p>
 * These helpers use synchronous one-time copy commands and are appropriate for asset initialization, not per-frame
 * streaming. Multi-buffer uploads record all copies into one command buffer and one queue submission.
 */
public final class BufferUploads {

    private BufferUploads() {
    }

    /**
     * One device-local buffer upload request. The source is consumed without advancing its position.
     */
    public record UploadRequest(ByteBuffer source, int deviceBufferUsage) {
        public UploadRequest {
            Objects.requireNonNull(source, "source");
            if(source.remaining() == 0) {
                throw new IllegalArgumentException("Upload source must not be empty");
            }
            if(deviceBufferUsage == 0) {
                throw new IllegalArgumentException("Destination buffer usage must not be zero");
            }
        }
    }

    /**
     * Creates a device-local buffer and uploads the remaining bytes of {@code source} through a temporary staging buffer.
     *
     * @param device logical device used for copy commands
     * @param allocator memory allocator
     * @param queue transfer-capable queue
     * @param commandPool command pool compatible with the queue family
     * @param source source bytes
     * @param deviceBufferUsage usage bits for the destination buffer; transfer-destination is added automatically
     * @return uploaded device-local buffer
     */
    public static VulkanBuffer createDeviceLocalBuffer(
        VulkanDevice device,
        VulkanMemoryAllocator allocator,
        VkQueue queue,
        CommandPool commandPool,
        ByteBuffer source,
        int deviceBufferUsage
    ) {
        return createDeviceLocalBuffers(device, allocator, queue, commandPool,
            List.of(new UploadRequest(source, deviceBufferUsage))).get(0);
    }

    /**
     * Creates multiple device-local buffers and records all staging copies into one command buffer/submission.
     * <p>
     * Ownership of the returned buffers transfers to the caller in request order. Temporary staging buffers are closed
     * before the method returns. If validation, creation, recording, submission, or completion fails, all partially
     * created destination buffers are closed.
     *
     * @param device logical device used for copy commands
     * @param allocator memory allocator
     * @param queue transfer-capable queue
     * @param commandPool command pool compatible with the queue family
     * @param uploads non-empty upload requests
     * @return uploaded device-local buffers in request order
     */
    public static List<VulkanBuffer> createDeviceLocalBuffers(
        VulkanDevice device,
        VulkanMemoryAllocator allocator,
        VkQueue queue,
        CommandPool commandPool,
        List<UploadRequest> uploads
    ) {
        Objects.requireNonNull(uploads, "uploads");
        if(uploads.isEmpty()) {
            throw new IllegalArgumentException("At least one buffer upload is required");
        }

        List<VulkanBuffer> stagingBuffers = new ArrayList<>(uploads.size());
        List<VulkanBuffer> destinationBuffers = new ArrayList<>(uploads.size());
        List<Integer> uploadSizes = new ArrayList<>(uploads.size());
        boolean success = false;
        try {
            for(UploadRequest upload : uploads) {
                Objects.requireNonNull(upload, "upload");
                ByteBuffer source = upload.source();
                int bytes = source.remaining();
                if(bytes == 0) {
                    throw new IllegalArgumentException("Upload source must not be empty");
                }

                VulkanBuffer staging = new VulkanBuffer.Builder()
                    .setLength(bytes)
                    .setSize(1)
                    .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .setMemoryIntent(MemoryIntent.STAGING_UPLOAD)
                    .build(allocator);
                stagingBuffers.add(staging);
                staging.write(0, source);

                VulkanBuffer destination = new VulkanBuffer.Builder()
                    .setLength(bytes)
                    .setSize(1)
                    .setBufferUsage(upload.deviceBufferUsage() | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                    .build(allocator);
                destinationBuffers.add(destination);
                uploadSizes.add(bytes);
            }

            List<VulkanBuffer> stagingSnapshot = List.copyOf(stagingBuffers);
            List<VulkanBuffer> destinationSnapshot = List.copyOf(destinationBuffers);
            List<Integer> sizeSnapshot = List.copyOf(uploadSizes);
            CommandBufferUtils.executeOneTimeCommands(device, queue, commandPool, (commandBuffer, stack) -> {
                for(int i = 0; i < stagingSnapshot.size(); i++) {
                    VkBufferCopy.Buffer pRegions = VkBufferCopy.calloc(1, stack);
                    pRegions.get(0).size(sizeSnapshot.get(i));
                    commandBuffer.copyBufferCmd(stagingSnapshot.get(i), destinationSnapshot.get(i), pRegions);
                }
            });
            success = true;
            return List.copyOf(destinationBuffers);
        } finally {
            for(VulkanBuffer staging : stagingBuffers) {
                staging.close();
            }
            if(!success) {
                for(VulkanBuffer destination : destinationBuffers) {
                    destination.close();
                }
            }
        }
    }
}
