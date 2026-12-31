package ca.artemis.engine.render.swapchain;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkSubmitInfo;

import ca.artemis.engine.render.RenderData;
import ca.artemis.engine.render.Renderer;
import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.commands.PrimaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.engine.render.debug.GpuProfiler;
import ca.artemis.engine.render.debug.VkDebug;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanPhysicalDevice;
import ca.artemis.vulkan.api.context.VulkanSurface;
import ca.artemis.vulkan.api.framebuffer.FramebufferObject;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.framebuffer.SurfaceSupportDetails;
import ca.artemis.vulkan.api.framebuffer.Swapchain;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.vulkan.api.synchronization.VulkanFence;
import ca.artemis.vulkan.api.synchronization.VulkanSemaphore;
import ca.artemis.engine.render.vulkan.ShaderProgram;

public class SwapchainRenderer extends Renderer<SwapchainRenderData, Swapchain, SwapchainShaderProgram> {

    //TempStuff
    private List<CommandPool> commandPools;
    private List<PrimaryCommandBuffer> commandBuffers;

    private Renderer<? extends RenderData, ? extends FramebufferObject, ? extends ShaderProgram> renderSource;
    private List<VulkanSemaphore> imageAvailableSemaphores;

    public SwapchainRenderer(VulkanContext context, Renderer<? extends RenderData, ? extends FramebufferObject, ? extends ShaderProgram> renderSource) {
        super(context, renderSource.getSignalSemaphores());

        this.renderSource = renderSource;

        createCommandPools(context.getDevice(), context.getPhysicalDevice());
        createCommandBuffers(context.getDevice());
    }

    @Override
    public void close() throws Exception {
        VulkanDevice device = context.getDevice();

        for(VulkanSemaphore imageAvailableSemaphore : imageAvailableSemaphores) {
            imageAvailableSemaphore.close();
        }
        for(PrimaryCommandBuffer commandBuffer : commandBuffers) {
            commandBuffer.close();
        }
        for(CommandPool commandPool : commandPools) {
            commandPool.close();
        }

        super.close();
    }

    @Override
    protected RenderPass createRenderPass() {
        VulkanDevice device = context.getDevice();
        SurfaceSupportDetails surfaceSupportDetails = context.getSurfaceSupportDetails();

        return new RenderPass.Builder()
            .addColorAttachment(new RenderPass.Attachment()
                .setFormat(surfaceSupportDetails.getSurfaceFormat().format())
                .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_CLEAR)
                .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_STORE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
                .setFinalLayout(KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR))
            .build(device);
    }

    @Override
    protected Swapchain createFramebufferObject() {
        VulkanDevice device = context.getDevice();
        VulkanSurface surface = context.getSurface();
        SurfaceSupportDetails surfaceSupportDetails = context.getSurfaceSupportDetails();

        return new Swapchain.Builder()
            .setVulkanSurface(surface)
            .setRenderPass(renderPass)
            .setSurfaceSupportDetails(surfaceSupportDetails)
            .build(device);
    }

    @Override
    protected SwapchainShaderProgram createShaderProgram() {
        VulkanDevice device = context.getDevice();

        return new SwapchainShaderProgram(context, renderPass);
    }

    @Override
    protected void createSynchronizationObjects() {
        VulkanDevice device = context.getDevice();

        this.imageAvailableSemaphores = new ArrayList<>();
        this.signalSemaphores = new ArrayList<>();
        this.inFlightFences = new ArrayList<>();

        for(int i = 0; i < framebufferObject.getImageCount(); i++) {
            imageAvailableSemaphores.add(new VulkanSemaphore(device));
            signalSemaphores.add(new VulkanSemaphore(device));
        }
        
        for(int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            inFlightFences.add(new VulkanFence(device));
        }
    }

    //We acquire the next available swapchain image
    //QUESTION: Why wait for fence
    //We signal that the image is available with the imageAvailableSemaphore
    //If the KHR is out of date, we need to recreate the swapchain
    public int acquireNextSwapchainImage(MemoryStack stack, VulkanContext context) {
        VulkanFence inFlightFence = inFlightFences.get(renderData.getFrameIndex());
        inFlightFence.waitIndefinitely(stack);

        // At this point all GPU work that used this frame slot is complete
        // (the swapchain pass is the last submission in the chain), so
        // timestamp readback for its query pool is consistent.
        GpuProfiler profiler = GpuProfiler.instance();
        if(profiler != null) {
            profiler.collect(renderData.getFrameIndex());
        }

        IntBuffer pImageIndex = stack.callocInt(1);
        int result = KHRSwapchain.vkAcquireNextImageKHR(context.getDevice().getHandle(), framebufferObject.getHandle(), Long.MAX_VALUE, imageAvailableSemaphores.get(renderData.getFrameIndex()).getHandle(), VK11.VK_NULL_HANDLE, pImageIndex);
        if(result != VK11.VK_SUCCESS && result != KHRSwapchain.VK_SUBOPTIMAL_KHR) {
            throw new RuntimeException("Failed to acquire swapchain image!");
        } 
        inFlightFence.reset(stack);
        renderData.setImageIndex(pImageIndex.get(0));
        
        if(result == KHRSwapchain.VK_SUBOPTIMAL_KHR) {
            LongBuffer pWaitSemaphores = stack.callocLong(1);
            pWaitSemaphores.put(0, imageAvailableSemaphores.get(renderData.getFrameIndex()).getHandle());

            IntBuffer pWaitDstStageMask = stack.callocInt(1);
            pWaitDstStageMask.put(0, VK11.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT);

            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack);
            submitInfo.sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO);
            submitInfo.pWaitSemaphores(pWaitSemaphores);
            submitInfo.waitSemaphoreCount(1);
            submitInfo.pWaitDstStageMask(pWaitDstStageMask);

            VK11.vkQueueSubmit(context.getDevice().getGraphicsQueue(), submitInfo, inFlightFence.getHandle());
        }

        return result;
    }

    //We need to wait for the previous render to be finished and for the image to be available
    //We need to render using the renderData
    @Override
    public void render(MemoryStack stack, VulkanContext context) {
        int waitSemaphoreCount = waitSemaphores == null ? 1 : 2;

        LongBuffer pWaitSemaphores = stack.callocLong(waitSemaphoreCount);
        pWaitSemaphores.put(0, imageAvailableSemaphores.get(renderData.getFrameIndex()).getHandle());
        if(waitSemaphoreCount == 2) {
            pWaitSemaphores.put(1, waitSemaphores.get(renderData.getFrameIndex()).getHandle());
        }

        IntBuffer pWaitDstStageMask = stack.callocInt(waitSemaphoreCount);
        pWaitDstStageMask.put(0, VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
        if(waitSemaphoreCount == 2) {
            // The upstream post/entity image is sampled in the fragment shader, so the
            // semaphore wait must cover that stage rather than only color attachment writes.
            pWaitDstStageMask.put(1, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
        }

        LongBuffer pSignalSemaphores = stack.callocLong(1);
        pSignalSemaphores.put(0, signalSemaphores.get(renderData.getImageIndex()).getHandle());

        VulkanFramebuffer framebuffer = framebufferObject.getFramebuffer(renderData.getImageIndex());
        recordCommandBuffer(stack, framebuffer,  framebuffer.getWidth(), framebuffer.getHeight(), renderData.getFrameIndex());
        submitPrimaryCommandBuffer(stack, context, waitSemaphoreCount, pWaitSemaphores, pWaitDstStageMask, pSignalSemaphores, inFlightFences.get(renderData.getFrameIndex()), renderData.getFrameIndex());
    }


    //When the signalSempahre is signal we know the render is finished and we can present the render target
    //We recreate the swapchain if needed.
    public int present(MemoryStack stack, VulkanContext context) {
        IntBuffer pImageIndex = stack.callocInt(1);
        pImageIndex.put(0, renderData.getImageIndex());

        LongBuffer pSignalSemaphores = stack.callocLong(1);
        pSignalSemaphores.put(0, signalSemaphores.get(renderData.getImageIndex()).getHandle());

        VkPresentInfoKHR presentInfo = VkPresentInfoKHR.calloc(stack);
        presentInfo.sType(KHRSwapchain.VK_STRUCTURE_TYPE_PRESENT_INFO_KHR);
        presentInfo.pWaitSemaphores(pSignalSemaphores);

        LongBuffer pSwapChains = stack.callocLong(1);
        pSwapChains.put(0, framebufferObject.getHandle());

        presentInfo.swapchainCount(1);
        presentInfo.pSwapchains(pSwapChains);
        presentInfo.pImageIndices(pImageIndex);

        int result = KHRSwapchain.vkQueuePresentKHR(context.getDevice().getGraphicsQueue(), presentInfo);
        if(result != VK11.VK_SUCCESS && result != KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR && result != KHRSwapchain.VK_SUBOPTIMAL_KHR) {
            throw new RuntimeException("failed to present swap chain image!");
        }
        return result;
    }

    //TempStuff
    public void createCommandPools(VulkanDevice device, VulkanPhysicalDevice physicalDevice) {
        this.commandPools = new ArrayList<>();
        int queueFamilyIndex = physicalDevice.getQueueFamilies().get(0).getIndex(); //TODO: Find a better way to get this ....

        for(int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            commandPools.add(new CommandPool(device, queueFamilyIndex, VK11.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT));
        }
    }

    private void createCommandBuffers(VulkanDevice device) {
        this.commandBuffers = new ArrayList<>();
        for(int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            commandBuffers.add(new PrimaryCommandBuffer(device, commandPools.get(i)));
        }
    }

    public void recordCommandBuffer(MemoryStack stack, VulkanFramebuffer framebuffer, int width, int height, int frameIndex) {
        VkClearValue.Buffer pClearValues = VkClearValue.calloc(1, stack);
        pClearValues.get(0).color().float32(0, 0.0f);
        pClearValues.get(0).color().float32(1, 0.0f);
        pClearValues.get(0).color().float32(2, 0.0f);
        pClearValues.get(0).color().float32(3, 1.0f);
        
        PrimaryCommandBuffer commandBuffer = commandBuffers.get(frameIndex);

        commandBuffer.reset();
        commandBuffer.beginRecording(stack, 0);
        GpuProfiler profiler = GpuProfiler.instance();
        if(profiler != null) {
            profiler.cmdWriteTimestamp(commandBuffer.getCommandBuffer(), frameIndex, 4, VK11.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT);
        }
        VkDebug.beginLabel(commandBuffer.getCommandBuffer(), stack, "swapchain-pass", 1.0f, 0.5f, 0.2f);
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), framebuffer.getHandle(), width, height, pClearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);

        commandBuffer.bindPipelineCmd(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, shaderProgram.getGraphicsPipeline());
        commandBuffer.bindVertexBufferCmd(stack, renderData.getQuad().getVertexBuffer());
        commandBuffer.bindIndexBufferCmd(renderData.getQuad().getIndexBuffer());
        commandBuffer.bindDescriptorSetsCmd(stack, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, shaderProgram.getGraphicsPipeline().getPipelineLayout(), renderData.getDescriptorSet(frameIndex));
        commandBuffer.drawIndexedCmd(Math.toIntExact(renderData.getQuad().getIndexBuffer().getLength()), 1);

        commandBuffer.endRenderPassCmd();
        if(profiler != null) {
            profiler.cmdWriteTimestamp(commandBuffer.getCommandBuffer(), frameIndex, 5, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
        }
        VkDebug.endLabel(commandBuffer.getCommandBuffer());
        commandBuffer.endRecording();
    }

    public void submitPrimaryCommandBuffer(MemoryStack stack, VulkanContext context, int waitSemaphoreCount, LongBuffer pWaitSemaphores, IntBuffer pWaitDstStageMask, LongBuffer pSignalSemaphores, VulkanFence inFlightFence, int frameIndex) {
        VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack);
        submitInfo.sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO);

        submitInfo.waitSemaphoreCount(waitSemaphoreCount);
        submitInfo.pWaitSemaphores(pWaitSemaphores);
        submitInfo.pWaitDstStageMask(pWaitDstStageMask);

        PointerBuffer pCommandBuffers = stack.callocPointer(1);
        pCommandBuffers.put(0, commandBuffers.get(frameIndex).getCommandBuffer());

        submitInfo.pCommandBuffers(pCommandBuffers);

        submitInfo.pSignalSemaphores(pSignalSemaphores);

        if(VK11.vkQueueSubmit(context.getDevice().getGraphicsQueue(), submitInfo, inFlightFence.getHandle()) != VK11.VK_SUCCESS) {
            throw new RuntimeException("Failed to submit draw command buffer!");
        }
    }

    public FramebufferObject getRenderSource() {
        return renderSource.getFramebufferObject();
    }
}
