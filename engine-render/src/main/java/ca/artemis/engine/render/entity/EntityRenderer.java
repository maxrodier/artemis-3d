package ca.artemis.engine.render.entity;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkSubmitInfo;

import ca.artemis.engine.render.Renderer;
import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.engine.render.RenderConfig;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.commands.PrimaryCommandBuffer;
import ca.artemis.vulkan.api.commands.SecondaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.engine.render.debug.GpuProfiler;
import ca.artemis.engine.render.debug.VkDebug;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.context.VulkanPhysicalDevice;
import ca.artemis.vulkan.api.framebuffer.FramebufferObject;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.framebuffer.SurfaceSupportDetails;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.vulkan.api.synchronization.VulkanFence;
import ca.artemis.vulkan.api.synchronization.VulkanSemaphore;

public class EntityRenderer extends Renderer<EntityRenderData, FramebufferObject, EntityShaderProgram> {

    /** Recorded into the primary command buffer before the main render pass (e.g. shadow cascades). */
    public interface PreMainPass {
        void record(MemoryStack stack, org.lwjgl.vulkan.VkCommandBuffer cb, int frameIndex);
    }

    private PreMainPass preMainPass;
    private final float[] clearColor = {0.45f, 0.58f, 0.72f};

    public void setClearColor(float[] rgb) {
        System.arraycopy(rgb, 0, clearColor, 0, 3);
    }

    public void setPreMainPass(PreMainPass hook) {
        this.preMainPass = hook;
    }

    //TempStuff
    private List<CommandPool> commandPools;
    private List<PrimaryCommandBuffer> commandBuffers;
    private HashMap<String, List<SecondaryCommandBuffer>> secondaryCommandBuffersMaps;
    private final HashMap<String, List<CommandPool>> secondaryCommandPoolsMaps = new HashMap<>();
    private List<List<List<String>>> executionLists; // [frame][subpass]

	public EntityRenderer(VulkanContext context, List<VulkanSemaphore> waitSemaphores) {
        super(context, waitSemaphores);

        createCommandPools(context.getDevice(), context.getPhysicalDevice());
        createCommandBuffers(context.getDevice());

        this.secondaryCommandBuffersMaps = new HashMap<>();

        this.executionLists = new ArrayList<>();
        for(int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            List<List<String>> perSubpass = new ArrayList<>();
            for (int sp = 0; sp < 3; sp++) perSubpass.add(new ArrayList<>());
            executionLists.add(perSubpass);
        }
    }

    @Override
    public void close() throws Exception {
        VulkanDevice device = context.getDevice();
        if (secondaryCommandBuffersMaps != null) {
            for (List<SecondaryCommandBuffer> buffers : secondaryCommandBuffersMaps.values()) {
                for (SecondaryCommandBuffer buffer : buffers) buffer.close();
            }
        }
        for (List<CommandPool> pools : secondaryCommandPoolsMaps.values()) {
            for (CommandPool pool : pools) pool.close();
        }
        for (PrimaryCommandBuffer buffer : commandBuffers) buffer.close();
        for (CommandPool pool : commandPools) pool.close();
        super.close();
    }

    @Override
    protected RenderPass createRenderPass() {
        VulkanDevice device = context.getDevice();
        if (RenderConfig.DEFERRED) return createDeferredRenderPass(device);

        return new RenderPass.Builder()
            .addColorAttachment(new RenderPass.Attachment()
                .setFormat(VK11.VK_FORMAT_R16G16B16A16_SFLOAT)
                .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_CLEAR)
                .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_STORE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
                .setFinalLayout(VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL))
            .setDepthAttachment(new RenderPass.Attachment()
                .setFormat(VK11.VK_FORMAT_D32_SFLOAT)
                .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_CLEAR)
                .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
                .setFinalLayout(VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL))
            .build(device);
    }

    public static final int GBUFFER_ALBEDO_FORMAT = VK11.VK_FORMAT_R8G8B8A8_UNORM;
    public static final int GBUFFER_NORMAL_FORMAT = VK11.VK_FORMAT_R16G16B16A16_SFLOAT;
    public static final int GBUFFER_BAKED_FORMAT = VK11.VK_FORMAT_R8G8B8A8_UNORM;

    private static RenderPass.Attachment gbufferAttachment(int format) {
        return new RenderPass.Attachment()
            .setFormat(format)
            .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
            .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
            .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
            .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
            .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
            .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
            .setFinalLayout(VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    /**
     * Single render pass, three subpasses:
     * 0 G-buffer fill (albedo, normal, baked/AO + depth), 1 lighting resolve (inputs -> HDR colour),
     * 2 forward water/blend over the lit image with read-only depth.
     * Attachments: 0 HDR colour, 1 albedo, 2 normal, 3 baked, 4 depth.
     */
    private RenderPass createDeferredRenderPass(VulkanDevice device) {
        int fragTests = VK11.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK11.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        int colorOut = VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        int dsRW = VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        int colRW = VK11.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        return new RenderPass.Builder()
            .addColorAttachment(new RenderPass.Attachment()
                .setFormat(VK11.VK_FORMAT_R16G16B16A16_SFLOAT)
                .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_CLEAR)
                .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_STORE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
                .setFinalLayout(VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL))
            .addColorAttachment(gbufferAttachment(GBUFFER_ALBEDO_FORMAT))
            .addColorAttachment(gbufferAttachment(GBUFFER_NORMAL_FORMAT))
            .addColorAttachment(gbufferAttachment(GBUFFER_BAKED_FORMAT))
            .setDepthAttachment(new RenderPass.Attachment()
                .setFormat(VK11.VK_FORMAT_D32_SFLOAT)
                .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_CLEAR)
                .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
                .setFinalLayout(VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL))
            .addSubpass(new RenderPass.Subpass(new int[]{1, 2, 3}, new int[]{}, RenderPass.Subpass.DepthMode.READ_WRITE))
            .addSubpass(new RenderPass.Subpass(new int[]{0}, new int[]{1, 2, 3, 4}, RenderPass.Subpass.DepthMode.NONE))
            .addSubpass(new RenderPass.Subpass(new int[]{0}, new int[]{}, RenderPass.Subpass.DepthMode.READ_ONLY))
            .addDependency(new RenderPass.Dependency(VK11.VK_SUBPASS_EXTERNAL, 0, colorOut | VK11.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT, colRW | dsRW,
                colorOut | fragTests, colRW | dsRW))
            .addDependency(new RenderPass.Dependency(0, 1, colorOut | VK11.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
                VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK11.VK_ACCESS_INPUT_ATTACHMENT_READ_BIT, VK11.VK_DEPENDENCY_BY_REGION_BIT))
            .addDependency(new RenderPass.Dependency(1, 2, colorOut, VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                colorOut | fragTests, colRW | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT, VK11.VK_DEPENDENCY_BY_REGION_BIT))
            .addDependency(new RenderPass.Dependency(0, 2, VK11.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT, VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                fragTests, VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT, VK11.VK_DEPENDENCY_BY_REGION_BIT))
            .build(device);
    }

    @Override
    protected FramebufferObject createFramebufferObject() {
        VulkanDevice device = context.getDevice();
        VulkanMemoryAllocator memoryAllocator = context.getMemoryAllocator();
        SurfaceSupportDetails surfaceSupportDetails = context.getSurfaceSupportDetails();

        FramebufferObject.Builder fbo = new FramebufferObject.Builder()
            .setRenderPass(renderPass)
            .setWidth(surfaceSupportDetails.getSurfaceExtent().width())
            .setHeight(surfaceSupportDetails.getSurfaceExtent().height())
            .setFormat(VK11.VK_FORMAT_R16G16B16A16_SFLOAT)
            .setImageUsage(VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT | VK11.VK_IMAGE_USAGE_STORAGE_BIT | VK11.VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
            .setDepthFormat(VK11.VK_FORMAT_D32_SFLOAT);
        if (RenderConfig.DEFERRED) {
            fbo.addExtraColorAttachment(GBUFFER_ALBEDO_FORMAT)
               .addExtraColorAttachment(GBUFFER_NORMAL_FORMAT)
               .addExtraColorAttachment(GBUFFER_BAKED_FORMAT);
        }
        return fbo.build(device, memoryAllocator);
    }

    @Override
    protected EntityShaderProgram createShaderProgram() {
        VulkanDevice device = context.getDevice();

        return new EntityShaderProgram(context, renderPass);
    }

    @Override
	protected void createSynchronizationObjects() {
        VulkanDevice device = context.getDevice();

        this.signalSemaphores = new ArrayList<>();
        this.inFlightFences = new ArrayList<>();

        for(int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            signalSemaphores.add(new VulkanSemaphore(device));
            inFlightFences.add(new VulkanFence(device));
        }
    }

    @Override
    public void render(MemoryStack stack, VulkanContext context) {
        
        LongBuffer pWaitSemaphores = null;
        IntBuffer pWaitDstStageMask = null;
        if(waitSemaphores != null) {
            pWaitSemaphores = stack.callocLong(1);
            pWaitSemaphores.put(0, waitSemaphores.get(renderData.getFrameIndex()).getHandle());

            pWaitDstStageMask = stack.callocInt(1);
            pWaitDstStageMask.put(0, VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);
        }

        LongBuffer pSignalSemaphores = stack.callocLong(1);
        pSignalSemaphores.put(0, signalSemaphores.get(renderData.getFrameIndex()).getHandle());

        VulkanFramebuffer framebuffer = framebufferObject.getFramebuffer(renderData.getFrameIndex());
        recordCommandBuffer(stack, framebuffer,  framebuffer.getWidth(), framebuffer.getHeight(), renderData.getFrameIndex());
        submitPrimaryCommandBuffer(stack, context, pWaitSemaphores, pWaitDstStageMask, pSignalSemaphores, inFlightFences.get(renderData.getFrameIndex()), renderData.getFrameIndex());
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

    public void addToExecutionList(String key, int frameIndex) {
        addToExecutionList(key, frameIndex, 0);
    }

    public void addToExecutionList(String key, int frameIndex, int subpass) {
        executionLists.get(frameIndex).get(subpass).add(key);
    }

    public List<SecondaryCommandBuffer> allocateSecondaryCommandBuffers(VulkanDevice device, String key) {
        if(secondaryCommandBuffersMaps.containsKey(key)) {
            throw new AssertionError("SecondaryCommandBuffers already allocated for the following key:" + key);
        }

        List<SecondaryCommandBuffer> secondaryCommandBuffers = new ArrayList<>();
        for(int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            secondaryCommandBuffers.add(new SecondaryCommandBuffer(device, commandPools.get(i)));
        }
        secondaryCommandBuffersMaps.put(key, secondaryCommandBuffers);

        return secondaryCommandBuffers;
    }

    /** Allocate secondary buffers with one dedicated pool per frame slot so they can be recorded concurrently. */
    public List<SecondaryCommandBuffer> allocateDedicatedSecondaryCommandBuffers(VulkanDevice device, String key) {
        if(secondaryCommandBuffersMaps.containsKey(key)) {
            throw new AssertionError("SecondaryCommandBuffers already allocated for the following key:" + key);
        }
        int queueFamilyIndex = context.getPhysicalDevice().getQueueFamilies().get(0).getIndex();
        List<CommandPool> pools = new ArrayList<>();
        List<SecondaryCommandBuffer> secondaryCommandBuffers = new ArrayList<>();
        for(int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            CommandPool pool = new CommandPool(device, queueFamilyIndex, VK11.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
            pools.add(pool);
            secondaryCommandBuffers.add(new SecondaryCommandBuffer(device, pool));
        }
        secondaryCommandPoolsMaps.put(key, pools);
        secondaryCommandBuffersMaps.put(key, secondaryCommandBuffers);
        return secondaryCommandBuffers;
    }

    /** Returns the dedicated pools previously allocated for a secondary-command-buffer key. */
    public List<CommandPool> getDedicatedSecondaryCommandPools(String key) {
        return secondaryCommandPoolsMaps.get(key);
    }

    public void recordCommandBuffer(MemoryStack stack, VulkanFramebuffer framebuffer, int width, int height, int frameIndex) {
        int clearCount = RenderConfig.DEFERRED ? 5 : 2;
        VkClearValue.Buffer pClearValues = VkClearValue.calloc(clearCount, stack);
        // sky-ish clear color (matches fog)
        pClearValues.get(0).color().float32(0, clearColor[0]);
        pClearValues.get(0).color().float32(1, clearColor[1]);
        pClearValues.get(0).color().float32(2, clearColor[2]);
        pClearValues.get(0).color().float32(3, 1.0f);
        pClearValues.get(clearCount - 1).depthStencil().depth(1.0f);
        
        PrimaryCommandBuffer commandBuffer = commandBuffers.get(frameIndex);

        commandBuffer.reset();
        commandBuffer.beginRecording(stack, 0);
        GpuProfiler profiler = GpuProfiler.instance();
        if(profiler != null) {
            profiler.cmdReset(commandBuffer.getCommandBuffer(), frameIndex);
            profiler.cmdWriteTimestamp(commandBuffer.getCommandBuffer(), frameIndex, 0, VK11.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT);
        }
        if (preMainPass != null) {
            if(profiler != null) {
                profiler.cmdWriteTimestamp(commandBuffer.getCommandBuffer(), frameIndex, 6, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
            }
            VkDebug.beginLabel(commandBuffer.getCommandBuffer(), stack, "shadow-pass", 0.9f, 0.7f, 0.2f);
            preMainPass.record(stack, commandBuffer.getCommandBuffer(), frameIndex);
            VkDebug.endLabel(commandBuffer.getCommandBuffer());
            if(profiler != null) {
                profiler.cmdWriteTimestamp(commandBuffer.getCommandBuffer(), frameIndex, 7, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
            }
        }
        VkDebug.beginLabel(commandBuffer.getCommandBuffer(), stack, "entity-pass", 0.2f, 0.6f, 1.0f);
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), framebuffer.getHandle(), width, height, pClearValues, VK11.VK_SUBPASS_CONTENTS_SECONDARY_COMMAND_BUFFERS);

        int subpassCount = RenderConfig.DEFERRED ? 3 : 1;
        for (int sp = 0; sp < subpassCount; sp++) {
            if (sp > 0) VK11.vkCmdNextSubpass(commandBuffer.getCommandBuffer(), VK11.VK_SUBPASS_CONTENTS_SECONDARY_COMMAND_BUFFERS);
            List<String> executionList = executionLists.get(frameIndex).get(sp);
            if (!executionList.isEmpty()) {
                PointerBuffer pSecondaryCommandBuffers = stack.callocPointer(executionList.size());
                for(int i = 0; i < executionList.size(); i++) {
                    pSecondaryCommandBuffers.put(i, secondaryCommandBuffersMaps.get(executionList.get(i)).get(frameIndex).getHandle());
                }
                VK11.vkCmdExecuteCommands(commandBuffer.getCommandBuffer(), pSecondaryCommandBuffers);
            }
            executionList.clear();
        }

        commandBuffer.endRenderPassCmd();
        if(profiler != null) {
            profiler.cmdWriteTimestamp(commandBuffer.getCommandBuffer(), frameIndex, 1, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
        }
        VkDebug.endLabel(commandBuffer.getCommandBuffer());
        commandBuffer.endRecording();
    }

    public void submitPrimaryCommandBuffer(MemoryStack stack, VulkanContext context, LongBuffer pWaitSemaphores, IntBuffer pWaitDstStageMask, LongBuffer pSignalSemaphores, VulkanFence inFlightFence, int frameIndex) {
        VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack);
        submitInfo.sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO);

        if(pWaitSemaphores != null) {
            submitInfo.waitSemaphoreCount(1);
            submitInfo.pWaitSemaphores(pWaitSemaphores);
            submitInfo.pWaitDstStageMask(pWaitDstStageMask);
        }

        PointerBuffer pCommandBuffers = stack.callocPointer(1);
        pCommandBuffers.put(0, commandBuffers.get(frameIndex).getCommandBuffer());

        submitInfo.pCommandBuffers(pCommandBuffers);

        submitInfo.pSignalSemaphores(pSignalSemaphores);

        if(VK11.vkQueueSubmit(context.getDevice().getGraphicsQueue(), submitInfo, inFlightFence.getHandle()) != VK11.VK_SUCCESS) {
            throw new RuntimeException("Failed to submit draw command buffer!");
        }
    }
}
