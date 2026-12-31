package ca.artemis.vulkan.api.commands;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandBufferInheritanceInfo;

import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;

/**
 * Secondary-level Vulkan command buffer intended for execution inside a primary command buffer.
 */
public class SecondaryCommandBuffer extends CommandBuffer {

    /**
     * Allocates one secondary command buffer.
     *
     * @param device logical device used for allocation
     * @param commandPool pool from which the command buffer is allocated
     * @throws ca.artemis.vulkan.api.error.VulkanException if allocation fails
     */
    public SecondaryCommandBuffer(VulkanDevice device, CommandPool commandPool) { 
        super(device, commandPool, createHandle(device, commandPool));
    }

    private static long createHandle(VulkanDevice device, CommandPool commandPool) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo pAllocateInfo = VkCommandBufferAllocateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                .commandPool(commandPool.getHandle())
                .level(VK11.VK_COMMAND_BUFFER_LEVEL_SECONDARY)
                .commandBufferCount(1);
    
            PointerBuffer pCommandBuffer = stack.callocPointer(1);
            int error = VK11.vkAllocateCommandBuffers(device.getHandle(), pAllocateInfo, pCommandBuffer);
            VulkanResult.check(error, "allocate command buffer");

            return pCommandBuffer.get(0);
        }
    }
    
    /**
     * Begins recording with inheritance information for subpass zero.
     *
     * @param stack memory stack used for temporary begin/inheritance memory
     * @param flags Vulkan command-buffer usage flags
     * @param renderPass compatible render pass
     * @param framebuffer compatible framebuffer
     * @throws ca.artemis.vulkan.api.error.VulkanException if recording cannot begin
     */
    public void beginRecording(MemoryStack stack, int flags, RenderPass renderPass, VulkanFramebuffer framebuffer) {
        beginRecording(stack, flags, renderPass, framebuffer, 0);
    }

    /**
     * Begins recording with inheritance information for an explicit subpass.
     *
     * @param stack memory stack used for temporary begin/inheritance memory
     * @param flags Vulkan command-buffer usage flags
     * @param renderPass compatible render pass
     * @param framebuffer compatible framebuffer
     * @param subpass inherited subpass index
     * @throws ca.artemis.vulkan.api.error.VulkanException if recording cannot begin
     */
    public void beginRecording(MemoryStack stack, int flags, RenderPass renderPass, VulkanFramebuffer framebuffer, int subpass) {
        validateBeginRecording();
        if(subpass < 0 || subpass >= renderPass.getSubpassCount()) {
            throw new IllegalArgumentException("Secondary command-buffer subpass " + subpass
                + " is outside the render-pass subpass count " + renderPass.getSubpassCount());
        }
        VkCommandBufferInheritanceInfo pInheritanceInfo = VkCommandBufferInheritanceInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_COMMAND_BUFFER_INHERITANCE_INFO)
            .renderPass(renderPass.getHandle())
            .subpass(subpass)
            .framebuffer(framebuffer.getHandle());
        
        VkCommandBufferBeginInfo pBeginInfo = VkCommandBufferBeginInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
            .flags(flags)
            .pInheritanceInfo(pInheritanceInfo);

        int error = VK11.vkBeginCommandBuffer(commandBuffer, pBeginInfo);
        VulkanResult.check(error, "begin recording command buffer");
        markRecordingStarted();
    }


}