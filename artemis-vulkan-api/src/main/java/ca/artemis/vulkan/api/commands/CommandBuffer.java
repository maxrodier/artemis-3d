package ca.artemis.vulkan.api.commands;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;

/**
 * Base wrapper for an allocated Vulkan command buffer.
 * <p>
 * Command methods are thin Vulkan command recordings. Host-visible recording state and command-pool thread confinement
 * are validated before commands are recorded, but this wrapper still does not perform synchronization. The caller remains
 * responsible for resource lifetimes, layout transitions, pending-execution lifetime, and queue synchronization.
 */
public class CommandBuffer extends NativeResource {

    protected final VulkanDevice device;
    protected final CommandPool commandPool;
    protected final long handle;
    protected final VkCommandBuffer commandBuffer;
    private final CommandBufferRecordingState recordingState = new CommandBufferRecordingState();
    private long recordingThreadId = -1;

    protected CommandBuffer(VulkanDevice device, CommandPool commandPool, long handle) {
        this.device = Objects.requireNonNull(device, "device");
        this.commandPool = Objects.requireNonNull(commandPool, "commandPool");
        this.handle = handle;
        commandPool.validateOwnerThread();
        this.commandBuffer = new VkCommandBuffer(this.handle, device.getHandle());
    }

    /**
     * Frees the command buffer from its owning pool.
     * <p>
     * The command buffer must not be pending execution on a queue when closed.
     */
    @Override
    protected void closeResource() {
        commandPool.validateOwnerThread();
        try(MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pHandle = stack.callocPointer(1);
            pHandle.put(0, handle);
            VK11.vkFreeCommandBuffers(device.getHandle(), commandPool.getHandle(), pHandle);
        }
    }

    /**
     * Resets the command buffer so it can be recorded again.
     *
     * @throws ca.artemis.vulkan.api.error.VulkanException if the reset fails
     */
    public void reset() {
        requireOpen();
        commandPool.validateOwnerThread();
        recordingState.validateReset();
        VulkanResult.check(VK11.vkResetCommandBuffer(commandBuffer, 0), "reset command buffer");
        recordingThreadId = -1;
        recordingState.markInitial();
    }

    public void endRecording() {
        requireOpen();
        validateRecordingThread();
        recordingState.validateEnd();
        int error = VK11.vkEndCommandBuffer(commandBuffer);
        VulkanResult.check(error, "end recording command buffer");
        recordingState.markRecorded();
    }

    /**
     * Validates that this buffer is ready to be included in a queue submission.
     * <p>
     * This validates host-visible recording state only. It does not prove that a previously submitted execution has completed.
     */
    public void validateReadyForSubmission() {
        requireOpen();
        recordingState.validateSubmittable();
    }

    protected void validateBeginRecording() {
        requireOpen();
        commandPool.validateOwnerThread();
        recordingState.validateBegin();
    }

    protected void markRecordingStarted() {
        recordingThreadId = Thread.currentThread().threadId();
        recordingState.markRecording();
    }

    protected void validateCommandRecording() {
        requireOpen();
        validateRecordingThread();
        recordingState.validateCommand();
    }

    private void validateRecordingThread() {
        if(recordingThreadId != -1 && Thread.currentThread().threadId() != recordingThreadId) {
            throw new IllegalStateException("Command buffer must be recorded only on its command pool's owning thread");
        }
    }

    /**
     * Records a pipeline bind command.
     *
     * @param pipelineBindPoint Vulkan pipeline bind point
     * @param pipeline pipeline to bind
     */
    public void bindPipelineCmd(int pipelineBindPoint, GraphicsPipeline pipeline) {
        validateCommandRecording();
        VK11.vkCmdBindPipeline(commandBuffer, pipelineBindPoint, pipeline.getHandle());
    }

    /**
     * Records binding of one vertex buffer at binding zero with offset zero.
     *
     * @param stack memory stack used for temporary native arrays
     * @param vertexBuffer vertex buffer to bind
     */
    public void bindVertexBufferCmd(MemoryStack stack, VulkanBuffer vertexBuffer) {
        validateCommandRecording();
        LongBuffer pBuffers = stack.callocLong(1);
        pBuffers.put(0, vertexBuffer.getHandle());

        LongBuffer pOffsets = stack.callocLong(1);
        pOffsets.put(0, 0L);

        VK11.vkCmdBindVertexBuffers(commandBuffer, 0, pBuffers, pOffsets);
    }


    /**
     * Records binding of multiple vertex buffers starting at an explicit first binding.
     *
     * @param stack memory stack used for temporary native arrays
     * @param firstBinding first vertex binding index
     * @param vertexBuffers buffers to bind
     * @param offsets byte offsets parallel to {@code vertexBuffers}
     */
    public void bindVertexBuffersCmd(MemoryStack stack, int firstBinding, VulkanBuffer[] vertexBuffers, long[] offsets) {
        validateCommandRecording();
        if(vertexBuffers.length == 0) {
            throw new IllegalArgumentException("At least one vertex buffer must be bound");
        }
        if(vertexBuffers.length != offsets.length) {
            throw new IllegalArgumentException("Vertex buffer and offset counts must match");
        }
        LongBuffer pBuffers = stack.callocLong(vertexBuffers.length);
        LongBuffer pOffsets = stack.callocLong(vertexBuffers.length);
        for(int i = 0; i < vertexBuffers.length; i++) {
            pBuffers.put(i, vertexBuffers[i].getHandle());
            pOffsets.put(i, offsets[i]);
        }
        VK11.vkCmdBindVertexBuffers(commandBuffer, firstBinding, pBuffers, pOffsets);
    }

    /**
     * Records binding of one index buffer at offset zero using unsigned 32-bit indices.
     *
     * @param indexBuffer index buffer to bind
     */
    public void bindIndexBufferCmd(VulkanBuffer indexBuffer) {
        bindIndexBufferCmd(indexBuffer, 0, VK11.VK_INDEX_TYPE_UINT32);
    }

    /**
     * Records binding of one index buffer with explicit byte offset and index type.
     *
     * @param indexBuffer index buffer to bind
     * @param offset byte offset within the index buffer
     * @param indexType Vulkan index type
     */
    public void bindIndexBufferCmd(VulkanBuffer indexBuffer, long offset, int indexType) {
        validateCommandRecording();
        VK11.vkCmdBindIndexBuffer(commandBuffer, indexBuffer.getHandle(), offset, indexType);
    }

    /**
     * Records binding of consecutive descriptor sets starting at first set zero.
     *
     * @param stack memory stack used for temporary native arrays
     * @param pipelineBindPoint Vulkan pipeline bind point
     * @param pipelineLayout pipeline layout compatible with the descriptor sets
     * @param descriptorSets descriptor sets to bind in order
     */
    public void bindDescriptorSetsCmd(MemoryStack stack, int pipelineBindPoint, long pipelineLayout, DescriptorSet... descriptorSets) {
        validateCommandRecording();
        LongBuffer pDescriptorSets = stack.callocLong(descriptorSets.length);
        for(int i = 0; i < descriptorSets.length; i++) {
            pDescriptorSets.put(i, descriptorSets[i].getHandle());
        }
        VK11.vkCmdBindDescriptorSets(commandBuffer, pipelineBindPoint, pipelineLayout, 0, pDescriptorSets, null);
    }

    public void setViewportCmd(VkViewport.Buffer pViewports) {
        validateCommandRecording();
        VK11.vkCmdSetViewport(commandBuffer, 0, pViewports);
    }

    public void setScissorCmd(VkRect2D.Buffer pScissors) {
        validateCommandRecording();
        VK11.vkCmdSetScissor(commandBuffer, 0, pScissors);
    }

    public void copyBufferCmd(VulkanBuffer srcBuffer, VulkanBuffer dstBuffer, VkBufferCopy.Buffer pRegions) {
        validateCommandRecording();
        VK11.vkCmdCopyBuffer(commandBuffer, srcBuffer.getHandle(), dstBuffer.getHandle(), pRegions);
    }

    public void copyBufferToImage(VulkanBuffer buffer, VulkanImage image, VkBufferImageCopy.Buffer pRegions) {
        validateCommandRecording();
        VK11.vkCmdCopyBufferToImage(commandBuffer, buffer.getHandle(), image.getHandle(), VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, pRegions);
    }

    /**
     * Records copying a raw image handle into a buffer.
     * <p>
     * This overload exists for images not owned by a {@link VulkanImage} wrapper, most importantly swapchain images.
     * Ownership is not transferred, and the caller remains responsible for layout transitions and synchronization.
     *
     * @param imageHandle raw Vulkan image handle
     * @param imageLayout current image layout required by the copy
     * @param buffer destination buffer
     * @param pRegions copy regions
     */
    public void copyImageToBufferCmd(long imageHandle, int imageLayout, VulkanBuffer buffer, VkBufferImageCopy.Buffer pRegions) {
        validateCommandRecording();
        VK11.vkCmdCopyImageToBuffer(commandBuffer, imageHandle, imageLayout, buffer.getHandle(), pRegions);
    }

    public void pipelineBarrierCmd(int sourceStage, int destinationStage, VkImageMemoryBarrier.Buffer pBarriers) {
        pipelineBarrierCmd(sourceStage, destinationStage, null, pBarriers);
    }

    /**
     * Records a pipeline barrier containing optional buffer and image barriers.
     *
     * @param sourceStage source pipeline-stage mask
     * @param destinationStage destination pipeline-stage mask
     * @param pBufferBarriers buffer memory barriers, or null
     * @param pImageBarriers image memory barriers, or null
     */
    public void pipelineBarrierCmd(int sourceStage, int destinationStage, VkBufferMemoryBarrier.Buffer pBufferBarriers, VkImageMemoryBarrier.Buffer pImageBarriers) {
        validateCommandRecording();
        if(pBufferBarriers == null && pImageBarriers == null) {
            throw new IllegalArgumentException("Pipeline barrier requires at least one buffer or image barrier");
        }
        VK11.vkCmdPipelineBarrier(commandBuffer, sourceStage, destinationStage, 0, null, pBufferBarriers, pImageBarriers);
    }

    public void blitImageCmd(VulkanImage srcImage, int srcImageLayout, VulkanImage dstImage, int dstImageLayout, VkImageBlit.Buffer pBlits, int filter) {
        validateCommandRecording();
        VK11.vkCmdBlitImage(commandBuffer, srcImage.getHandle(), srcImageLayout, dstImage.getHandle(), dstImageLayout, pBlits, filter);
    }

    /**
     * Records a non-indexed draw starting at vertex and instance zero.
     *
     * @param vertexCount number of vertices to draw
     * @param instanceCount number of instances to draw
     */
    public void drawCmd(int vertexCount, int instanceCount) {
        validateCommandRecording();
        VK11.vkCmdDraw(commandBuffer, vertexCount, instanceCount, 0, 0);
    }

    /**
     * Records push-constant data for a pipeline layout.
     */
    public void pushConstantsCmd(long pipelineLayout, int stageFlags, int offset, ByteBuffer data) {
        validateCommandRecording();
        VK11.vkCmdPushConstants(commandBuffer, pipelineLayout, stageFlags, offset, data);
    }

    /**
     * Records an indexed draw starting at the first index, first vertex offset, and first instance.
     *
     * @param indexCount number of indices to draw
     * @param instanceCount number of instances to draw
     */
    public void drawIndexedCmd(int indexCount, int instanceCount) {
        validateCommandRecording();
        VK11.vkCmdDrawIndexed(commandBuffer, indexCount, instanceCount, 0, 0, 0);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }
    public VkCommandBuffer getCommandBuffer() {
        requireOpen();
        return commandBuffer;
    }
}