package ca.artemis.vulkan.api.commands;

import java.util.Objects;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;

import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.context.VulkanDevice;

/**
 * Primary-level Vulkan command buffer.
 * <p>
 * Primary command buffers can be submitted directly to a queue and can contain render-pass commands.
 */
public class PrimaryCommandBuffer extends CommandBuffer {

    /**
     * Allocates one primary command buffer.
     *
     * @param device logical device used for allocation
     * @param commandPool pool from which the command buffer is allocated
     * @throws ca.artemis.vulkan.api.error.VulkanException if allocation fails
     */
    public PrimaryCommandBuffer(VulkanDevice device, CommandPool commandPool) {
        super(device, commandPool, createHandle(device, commandPool));
    }

    private static long createHandle(VulkanDevice device, CommandPool commandPool) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo pAllocateInfo = VkCommandBufferAllocateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                .commandPool(commandPool.getHandle())
                .level(VK11.VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                .commandBufferCount(1);
    
            PointerBuffer pCommandBuffer = stack.callocPointer(1);
            int error = VK11.vkAllocateCommandBuffers(device.getHandle(), pAllocateInfo, pCommandBuffer);
            VulkanResult.check(error, "allocate command buffer");

            return pCommandBuffer.get(0);
        }
    }
    
    /**
     * Begins recording the command buffer.
     *
     * @param stack memory stack used for temporary begin-info memory
     * @param flags Vulkan command-buffer usage flags
     * @throws ca.artemis.vulkan.api.error.VulkanException if recording cannot begin
     */
    public void beginRecording(MemoryStack stack, int flags) {
        validateBeginRecording();
        VkCommandBufferBeginInfo pBeginInfo = VkCommandBufferBeginInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
            .flags(flags);

        int error = VK11.vkBeginCommandBuffer(commandBuffer, pBeginInfo);
        VulkanResult.check(error, "begin recording command buffer");
        markRecordingStarted();
    }

    /**
     * Records the beginning of a classic Vulkan render pass.
     *
     * @param stack memory stack used for temporary begin-info memory
     * @param renderPass render-pass handle
     * @param framebuffer framebuffer handle
     * @param width render-area width in pixels
     * @param height render-area height in pixels
     * @param pClearValues clear values matching the render-pass attachments
     * @param flags subpass contents flags
     */
    public void beginRenderPassCmd(MemoryStack stack, long renderPass, long framebuffer, int width, int height, VkClearValue.Buffer pClearValues, int flags) {
        validateCommandRecording();
        VkRenderPassBeginInfo pRenderPassBegin = VkRenderPassBeginInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
            .renderPass(renderPass)
            .framebuffer(framebuffer)
            .renderArea(ra -> ra.extent(it -> it.width(width).height(height)))
            .pClearValues(pClearValues);

        VK11.vkCmdBeginRenderPass(commandBuffer, pRenderPassBegin, flags);
    }


    /**
     * Records execution of one or more fully recorded secondary command buffers.
     * <p>
     * This is a thin {@code vkCmdExecuteCommands} recording operation. The primary buffer must currently be recording,
     * and each secondary buffer must already be in the recorded state. Render-pass compatibility and lifetime remain
     * the caller's responsibility.
     *
     * @param stack memory stack used for the temporary native handle array
     * @param secondaryCommandBuffers recorded secondary command buffers to execute
     */
    public void executeCommandsCmd(MemoryStack stack, SecondaryCommandBuffer... secondaryCommandBuffers) {
        validateCommandRecording();
        if(secondaryCommandBuffers.length == 0) {
            throw new IllegalArgumentException("At least one secondary command buffer must be executed");
        }
        PointerBuffer pCommandBuffers = stack.callocPointer(secondaryCommandBuffers.length);
        for(int i = 0; i < secondaryCommandBuffers.length; i++) {
            SecondaryCommandBuffer secondaryCommandBuffer = Objects.requireNonNull(secondaryCommandBuffers[i], "secondaryCommandBuffer");
            secondaryCommandBuffer.validateReadyForSubmission();
            pCommandBuffers.put(i, secondaryCommandBuffer.getHandle());
        }
        VK11.vkCmdExecuteCommands(commandBuffer, pCommandBuffers);
    }

    public void endRenderPassCmd() {
        validateCommandRecording();
        VK11.vkCmdEndRenderPass(commandBuffer);
    }
    

}