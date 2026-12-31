package ca.artemis.vulkan.api.commands;

import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceLayers;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkOffset3D;
import org.lwjgl.vulkan.VkQueue;

import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.synchronization.QueueSubmission;
import ca.artemis.vulkan.api.synchronization.VulkanFence;

/**
 * Convenience operations implemented with short-lived primary command buffers.
 * <p>
 * These methods submit synchronously and wait on a temporary completion fence. They are appropriate for initialization
 * or simple upload operations, not for per-frame rendering where explicit frame fences/semaphores are required.
 */
public class CommandBufferUtils {

    /**
     * Copies bytes between two buffers using a synchronous one-time command buffer.
     *
     * @param device logical device used to allocate the temporary command buffer
     * @param queue queue to which the copy is submitted
     * @param commandPool command pool used for the temporary command buffer
     * @param srcBuffer source buffer
     * @param dstBuffer destination buffer
     * @param size number of bytes to copy
     */
    public static void copyBuffer(VulkanDevice device, VkQueue queue, CommandPool commandPool, VulkanBuffer srcBuffer, VulkanBuffer dstBuffer, long size) {
        validateCopySize(size);
        executeOneTimeCommands(device, queue, commandPool,
            (commandBuffer, stack) -> recordCopyBuffer(commandBuffer, stack, srcBuffer, dstBuffer, size));
    }

    /**
     * Records a one-region buffer copy into an already recording command buffer.
     *
     * @param commandBuffer recording command buffer
     * @param stack memory stack used for temporary native memory
     * @param srcBuffer source buffer
     * @param dstBuffer destination buffer
     * @param size number of bytes to copy
     */
    public static void recordCopyBuffer(PrimaryCommandBuffer commandBuffer, MemoryStack stack, VulkanBuffer srcBuffer, VulkanBuffer dstBuffer, long size) {
        validateCopySize(size);
        VkBufferCopy.Buffer pRegions = VkBufferCopy.calloc(1, stack);
        pRegions.get(0).size(size);
        commandBuffer.copyBufferCmd(srcBuffer, dstBuffer, pRegions);
    }

    /**
     * Copies buffer data into the first mip level and array layer of a color image.
     * <p>
     * The image is assumed to already be in {@code VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL}.
     *
     * @param device logical device used to allocate the temporary command buffer
     * @param queue queue to which the copy is submitted
     * @param commandPool command pool used for the temporary command buffer
     * @param buffer source buffer
     * @param image destination image
     * @param width copy width in pixels
     * @param height copy height in pixels
     */
    public static void copyBufferToImage(VulkanDevice device, VkQueue queue, CommandPool commandPool, VulkanBuffer buffer, VulkanImage image, int width, int height) {
        validateImageCopyDimensions(width, height);
        executeOneTimeCommands(device, queue, commandPool,
            (commandBuffer, stack) -> recordCopyBufferToImage(commandBuffer, stack, buffer, image, width, height));
    }

    /**
     * Copies a tightly packed mip chain into successive image mip levels using explicit per-level buffer offsets.
     * <p>
     * The image is assumed to already be in {@code VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL}. Row data in the source
     * buffer is tightly packed for every level.
     *
     * @param device logical device used to allocate the temporary command buffer
     * @param queue queue to which the copy is submitted
     * @param commandPool command pool used for the temporary command buffer
     * @param buffer source buffer
     * @param image destination image
     * @param width base-level width in pixels
     * @param height base-level height in pixels
     * @param mipLevels number of mip levels to copy
     * @param levelOffsets byte offset of each mip level in the source buffer
     */
    public static void copyBufferToImageMipChain(VulkanDevice device, VkQueue queue, CommandPool commandPool,
                                                 VulkanBuffer buffer, VulkanImage image,
                                                 int width, int height, int mipLevels, long[] levelOffsets) {
        validateImageCopyDimensions(width, height);
        if(mipLevels <= 0) {
            throw new IllegalArgumentException("Mip level count must be positive");
        }
        Objects.requireNonNull(levelOffsets, "levelOffsets");
        if(levelOffsets.length < mipLevels) {
            throw new IllegalArgumentException("Mip level offset array must contain every copied level");
        }
        for(int i = 0; i < mipLevels; i++) {
            if(levelOffsets[i] < 0) {
                throw new IllegalArgumentException("Mip level buffer offsets must not be negative");
            }
        }

        executeOneTimeCommands(device, queue, commandPool, (commandBuffer, stack) -> {
            VkBufferImageCopy.Buffer pRegions = VkBufferImageCopy.calloc(mipLevels, stack);
            int levelWidth = width;
            int levelHeight = height;
            for(int level = 0; level < mipLevels; level++) {
                VkImageSubresourceLayers subresourceLayers = VkImageSubresourceLayers.calloc(stack)
                    .aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(level)
                    .baseArrayLayer(0)
                    .layerCount(1);
                final int extentWidth = levelWidth;
                final int extentHeight = levelHeight;
                pRegions.get(level)
                    .bufferOffset(levelOffsets[level])
                    .bufferRowLength(0)
                    .bufferImageHeight(0)
                    .imageSubresource(subresourceLayers)
                    .imageOffset(e -> e.set(0, 0, 0))
                    .imageExtent(e -> e.set(extentWidth, extentHeight, 1));
                levelWidth = Math.max(1, levelWidth / 2);
                levelHeight = Math.max(1, levelHeight / 2);
            }
            commandBuffer.copyBufferToImage(buffer, image, pRegions);
        });
    }

    /**
     * Records a tightly packed buffer-to-image copy into an already recording command buffer.
     *
     * @param commandBuffer recording command buffer
     * @param stack memory stack used for temporary native memory
     * @param buffer source buffer
     * @param image destination image in transfer-destination layout
     * @param width copy width in pixels
     * @param height copy height in pixels
     */
    public static void recordCopyBufferToImage(PrimaryCommandBuffer commandBuffer, MemoryStack stack, VulkanBuffer buffer, VulkanImage image, int width, int height) {
        validateImageCopyDimensions(width, height);
        VkImageSubresourceLayers subresourceLayers = VkImageSubresourceLayers.calloc(stack)
            .aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT)
            .mipLevel(0)
            .baseArrayLayer(0)
            .layerCount(1);

        VkBufferImageCopy.Buffer pRegions = VkBufferImageCopy.calloc(1, stack);
        pRegions.get(0)
            .bufferOffset(0)
            .bufferRowLength(0)
            .bufferImageHeight(0)
            .imageSubresource(subresourceLayers)
            .imageOffset(e -> e.set(0, 0, 0))
            .imageExtent(e -> e.set(width, height, 1));

        commandBuffer.copyBufferToImage(buffer, image, pRegions);
    }

    /**
     * Performs one of the explicitly supported image-layout transitions using a pipeline barrier.
     *
     * @param device logical device used to allocate the temporary command buffer
     * @param queue queue to which the barrier is submitted
     * @param commandPool command pool used for the temporary command buffer
     * @param image image whose subresources are transitioned
     * @param format image format, reserved for future aspect-selection refinement
     * @param oldLayout current image layout
     * @param newLayout desired image layout
     * @param mipLevels number of mip levels to transition
     * @throws IllegalStateException if the layout pair is not supported by this helper
     */
    public static void transitionImageLayout(VulkanDevice device, VkQueue queue, CommandPool commandPool, VulkanImage image, int format, int oldLayout, int newLayout, int mipLevels) {
        executeOneTimeCommands(device, queue, commandPool,
            (commandBuffer, stack) -> recordTransitionImageLayout(commandBuffer, stack, image, format, oldLayout, newLayout, mipLevels));
    }

    /**
     * Records one explicitly supported image-layout transition into an already recording command buffer.
     *
     * @param commandBuffer recording command buffer
     * @param stack memory stack used for temporary native memory
     * @param image image whose subresources are transitioned
     * @param format image format, reserved for future aspect-selection refinement
     * @param oldLayout current image layout
     * @param newLayout desired image layout
     * @param mipLevels number of mip levels to transition
     * @throws IllegalStateException if the layout pair is not supported by this helper
     */
    public static void recordTransitionImageLayout(PrimaryCommandBuffer commandBuffer, MemoryStack stack, VulkanImage image, int format, int oldLayout, int newLayout, int mipLevels) {
        if(mipLevels <= 0) {
            throw new IllegalArgumentException("Mip level count must be positive");
        }

        VkImageSubresourceRange pSubresourceRange = VkImageSubresourceRange.calloc(stack)
            .baseMipLevel(0)
            .levelCount(mipLevels)
            .baseArrayLayer(0)
            .layerCount(1);

        VkImageMemoryBarrier.Buffer pBarriers = VkImageMemoryBarrier.calloc(1, stack);
        pBarriers.get(0)
            .sType(VK11.VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
            .oldLayout(oldLayout)
            .newLayout(newLayout)
            .srcQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
            .dstQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
            .image(image.getHandle())
            .subresourceRange(pSubresourceRange);

        if(newLayout == VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
            pBarriers.get(0).subresourceRange().aspectMask(VK11.VK_IMAGE_ASPECT_DEPTH_BIT);
        } else {
            pBarriers.get(0).subresourceRange().aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT);
        }

        int sourceStage;
        int destinationStage;

        if(oldLayout == VK11.VK_IMAGE_LAYOUT_UNDEFINED && newLayout == VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
            pBarriers.get(0)
                .srcAccessMask(0)
                .dstAccessMask(VK11.VK_ACCESS_TRANSFER_WRITE_BIT);
            sourceStage = VK11.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            destinationStage = VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;
        } else if(oldLayout == VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL && newLayout == VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            pBarriers.get(0)
                .srcAccessMask(VK11.VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK11.VK_ACCESS_SHADER_READ_BIT);
            sourceStage = VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;
            destinationStage = VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        } else if(oldLayout == VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL && newLayout == VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
            pBarriers.get(0)
                .srcAccessMask(VK11.VK_ACCESS_SHADER_READ_BIT | VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                .dstAccessMask(VK11.VK_ACCESS_TRANSFER_READ_BIT);
            sourceStage = VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            destinationStage = VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;
        } else if(oldLayout == VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL && newLayout == VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            pBarriers.get(0)
                .srcAccessMask(VK11.VK_ACCESS_TRANSFER_READ_BIT)
                .dstAccessMask(VK11.VK_ACCESS_SHADER_READ_BIT);
            sourceStage = VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;
            destinationStage = VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        } else if(oldLayout == VK11.VK_IMAGE_LAYOUT_UNDEFINED && newLayout == VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
            pBarriers.get(0)
                .srcAccessMask(0)
                .dstAccessMask(VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
            sourceStage = VK11.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
            destinationStage = VK11.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
        } else {
            throw new IllegalStateException("Unsupported layout transition");
        }

        commandBuffer.pipelineBarrierCmd(sourceStage, destinationStage, pBarriers);
    }

    /**
     * Generates a mip chain with linear blits and transitions every level to shader-read-only layout.
     * <p>
     * The base level is expected to start in transfer-destination layout. Format feature support for linear blitting
     * is not checked by this helper and must be ensured by the caller.
     *
     * @param device logical device used to allocate the temporary command buffer
     * @param queue queue to which generation commands are submitted
     * @param commandPool command pool used for the temporary command buffer
     * @param image image whose mip chain is generated
     * @param width base-level width in pixels
     * @param height base-level height in pixels
     * @param mipLevels total number of mip levels
     */
    public static void generateMipmaps(VulkanDevice device, VkQueue queue, CommandPool commandPool, VulkanImage image, int width, int height, int mipLevels) {
        if(width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Image width and height must be positive");
        }
        if(mipLevels <= 0) {
            throw new IllegalArgumentException("Mip level count must be positive");
        }

        executeOneTimeCommands(device, queue, commandPool, (commandBuffer, stack) -> {
            VkImageMemoryBarrier.Buffer pBarriers = VkImageMemoryBarrier.calloc(1, stack);
            VkImageMemoryBarrier pBarrier = pBarriers.get(0);
            pBarrier
                .sType(VK11.VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                .image(image.getHandle())
                .srcQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
                .subresourceRange()
                    .aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseArrayLayer(0)
                    .layerCount(1)
                    .levelCount(1);

            int mipWidth = width;
            int mipHeight = height;

            for(int i = 1; i < mipLevels; i++) {
                pBarrier
                    .oldLayout(VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                    .newLayout(VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcAccessMask(VK11.VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK11.VK_ACCESS_TRANSFER_READ_BIT)
                    .subresourceRange().baseMipLevel(i - 1);
                commandBuffer.pipelineBarrierCmd(VK11.VK_PIPELINE_STAGE_TRANSFER_BIT, VK11.VK_PIPELINE_STAGE_TRANSFER_BIT, pBarriers);

                VkOffset3D.Buffer pSrcOffsets = VkOffset3D.calloc(2, stack);
                pSrcOffsets.get(0).set(0, 0, 0);
                pSrcOffsets.get(1).set(mipWidth, mipHeight, 1);
                VkImageSubresourceLayers pSrcSubresourceLayers = VkImageSubresourceLayers.calloc(stack)
                    .aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(i - 1)
                    .baseArrayLayer(0)
                    .layerCount(1);

                VkOffset3D.Buffer pDstOffsets = VkOffset3D.calloc(2, stack);
                pDstOffsets.get(0).set(0, 0, 0);
                pDstOffsets.get(1).set(mipWidth > 1 ? mipWidth / 2 : 1, mipHeight > 1 ? mipHeight / 2 : 1, 1);
                VkImageSubresourceLayers pDstSubresourceLayers = VkImageSubresourceLayers.calloc(stack)
                    .aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(i)
                    .baseArrayLayer(0)
                    .layerCount(1);

                VkImageBlit.Buffer pBlits = VkImageBlit.calloc(1, stack);
                pBlits.get(0)
                    .srcOffsets(pSrcOffsets)
                    .srcSubresource(pSrcSubresourceLayers)
                    .dstOffsets(pDstOffsets)
                    .dstSubresource(pDstSubresourceLayers);
                commandBuffer.blitImageCmd(image, VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image, VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, pBlits, VK11.VK_FILTER_LINEAR);

                pBarrier
                    .oldLayout(VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                    .srcAccessMask(VK11.VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(VK11.VK_ACCESS_SHADER_READ_BIT);
                commandBuffer.pipelineBarrierCmd(VK11.VK_PIPELINE_STAGE_TRANSFER_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, pBarriers);

                if(mipWidth > 1) mipWidth /= 2;
                if(mipHeight > 1) mipHeight /= 2;
            }

            pBarrier
                .oldLayout(VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL)
                .newLayout(VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                .srcAccessMask(VK11.VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(VK11.VK_ACCESS_SHADER_READ_BIT)
                .subresourceRange().baseMipLevel(mipLevels - 1);
            commandBuffer.pipelineBarrierCmd(VK11.VK_PIPELINE_STAGE_TRANSFER_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, pBarriers);
        });
    }

    /**
     * Records and submits one synchronous batch of initialization commands.
     * <p>
     * All commands recorded by {@code recorder} share one command buffer and one queue submission. Completion is
     * observed through a temporary fence rather than waiting for the entire queue to become idle. Queue access must be
     * externally synchronized by the caller.
     *
     * @param device logical device used for temporary objects
     * @param queue queue to which the batch is submitted
     * @param commandPool command pool compatible with the queue family
     * @param recorder command recording callback
     */
    public static void executeOneTimeCommands(VulkanDevice device, VkQueue queue, CommandPool commandPool, OneTimeCommandRecorder recorder) {
        Objects.requireNonNull(device, "device");
        Objects.requireNonNull(queue, "queue");
        Objects.requireNonNull(commandPool, "commandPool");
        Objects.requireNonNull(recorder, "recorder");
        try(MemoryStack stack = MemoryStack.stackPush()) {
            PrimaryCommandBuffer commandBuffer = new PrimaryCommandBuffer(device, commandPool);
            try {
                commandBuffer.beginRecording(stack, VK11.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
                recorder.record(commandBuffer, stack);
                commandBuffer.endRecording();
                submitOneTimeCommandBuffer(device, queue, commandBuffer, stack);
            } finally {
                commandBuffer.close();
            }
        }
    }

    private static void submitOneTimeCommandBuffer(VulkanDevice device, VkQueue queue, CommandBuffer commandBuffer, MemoryStack stack) {
        VulkanFence completionFence = new VulkanFence(device);
        try {
            completionFence.reset(stack);
            QueueSubmission.builder()
                .addCommandBuffer(commandBuffer)
                .build()
                .submit(queue, completionFence, "submit one-time command buffer");
            completionFence.waitIndefinitely(stack);
        } finally {
            completionFence.close();
        }
    }

    private static void validateCopySize(long size) {
        if(size <= 0) {
            throw new IllegalArgumentException("Copy size must be positive");
        }
    }

    private static void validateImageCopyDimensions(int width, int height) {
        if(width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Image copy width and height must be positive");
        }
    }

    /**
     * Callback that records commands into a one-time primary command buffer.
     */
    @FunctionalInterface
    public interface OneTimeCommandRecorder {
        void record(PrimaryCommandBuffer commandBuffer, MemoryStack stack);
    }
}
