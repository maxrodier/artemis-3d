package ca.artemis.engine.render.entity;

import java.nio.FloatBuffer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkSubmitInfo;

import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.commands.PrimaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.engine.render.debug.VkDebug;
import ca.artemis.vulkan.api.descriptor.DescriptorPool;
import ca.artemis.vulkan.api.descriptor.DescriptorType;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.vulkan.api.pipeline.ColorBlendState;
import ca.artemis.vulkan.api.pipeline.DepthStencilState;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.vulkan.api.pipeline.RasterizationState;
import ca.artemis.vulkan.api.pipeline.ShaderModule;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind;
import ca.artemis.vulkan.api.pipeline.VertexInputState;
import ca.artemis.vulkan.api.pipeline.ViewportState;

/**
 * Physically based sky (Hillaire 2020), Adanos-style: transmittance + multiple-scattering LUTs built once at
 * startup; every frame a sky-view LUT and an 8x1 "sky state" texture (direct light, ambient up/down, horizon,
 * sun disc) are rendered in the entity command buffer before the shadow cascades, and the state is copied on the
 * GPU into a small uniform buffer that light.frag / world.frag / particle.vert read the SAME frame (no CPU
 * readback, no latency). Fragment-pass implementation: engine-vulkan has no compute pipelines.
 */
public class AtmosphereLuts {

    public static final int TRANSMITTANCE_W = 256, TRANSMITTANCE_H = 64;
    public static final int MULTISCATTER_SIZE = 32;
    public static final int SKYVIEW_W = 256, SKYVIEW_H = 128;
    public static final int STATE_W = 8;
    public static final int STATE_BYTES = STATE_W * 16;
    private static final int LUT_FORMAT = VK11.VK_FORMAT_R16G16B16A16_SFLOAT;
    private static final int STATE_FORMAT = VK11.VK_FORMAT_R32G32B32A32_SFLOAT;
    /** AtmosphereUBO: 5 x vec4 */
    public static final int UBO_FLOATS = 20;
    private static final int F = ca.artemis.engine.render.RenderingEngine.MAX_FRAMES_IN_FLIGHT;

    private final VulkanContext context;
    private final VulkanDevice device;
    private final VulkanMemoryAllocator allocator;
    private final java.util.List<ShaderModule> shaderModules = new java.util.ArrayList<>();
    private final RenderPass lutPass, statePass;
    private final VulkanImage transmittance, multiScatter;
    private final VulkanImageView transmittanceView, multiScatterView;
    private final VulkanFramebuffer transmittanceFb, multiScatterFb;
    private final VulkanImage[] skyView = new VulkanImage[F], state = new VulkanImage[F];
    private final VulkanImageView[] skyViewView = new VulkanImageView[F], stateView = new VulkanImageView[F];
    private final VulkanFramebuffer[] skyViewFb = new VulkanFramebuffer[F], stateFb = new VulkanFramebuffer[F];
    private final VulkanBuffer[] ubo = new VulkanBuffer[F], stateBuffer = new VulkanBuffer[F];
    private final VulkanSampler clampSampler, skyViewSampler;
    private final DescriptorSetLayout layout;
    private final DescriptorPool pool;
    private final DescriptorSet[] sets = new DescriptorSet[F];
    private final GraphicsPipeline transmittancePipeline, multiScatterPipeline, skyViewPipeline, statePipeline;

    public AtmosphereLuts(VulkanContext context) {
        this.context = context;
        this.device = context.getDevice();
        this.allocator = context.getMemoryAllocator();

        lutPass = colorPass(LUT_FORMAT, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
            VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK11.VK_ACCESS_SHADER_READ_BIT,
            VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);
        statePass = colorPass(STATE_FORMAT, VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
            VK11.VK_PIPELINE_STAGE_TRANSFER_BIT, VK11.VK_ACCESS_TRANSFER_READ_BIT,
            VK11.VK_PIPELINE_STAGE_TRANSFER_BIT, VK11.VK_ACCESS_TRANSFER_READ_BIT);

        int sampled = VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT;
        transmittance = image(TRANSMITTANCE_W, TRANSMITTANCE_H, LUT_FORMAT, sampled);
        multiScatter = image(MULTISCATTER_SIZE, MULTISCATTER_SIZE, LUT_FORMAT, sampled);
        transmittanceView = view(transmittance, LUT_FORMAT);
        multiScatterView = view(multiScatter, LUT_FORMAT);
        transmittanceFb = framebuffer(lutPass, transmittanceView, TRANSMITTANCE_W, TRANSMITTANCE_H);
        multiScatterFb = framebuffer(lutPass, multiScatterView, MULTISCATTER_SIZE, MULTISCATTER_SIZE);
        for (int f = 0; f < F; f++) {
            skyView[f] = image(SKYVIEW_W, SKYVIEW_H, LUT_FORMAT, sampled);
            skyViewView[f] = view(skyView[f], LUT_FORMAT);
            skyViewFb[f] = framebuffer(lutPass, skyViewView[f], SKYVIEW_W, SKYVIEW_H);
            state[f] = image(STATE_W, 1, STATE_FORMAT, VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
            stateView[f] = view(state[f], STATE_FORMAT);
            stateFb[f] = framebuffer(statePass, stateView[f], STATE_W, 1);
            ubo[f] = new VulkanBuffer.Builder().setLength(1).setSize(UBO_FLOATS * 4)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT)
                .setMemoryIntent(MemoryIntent.HOST_VISIBLE).build(allocator);
            stateBuffer[f] = new VulkanBuffer.Builder().setLength(1).setSize(STATE_BYTES)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL).build(allocator);
        }
        clampSampler = new VulkanSampler.Builder()
            .setAddressModeU(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).setAddressModeV(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .setAddressModeW(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).setMaxLod(0).build(device);
        skyViewSampler = new VulkanSampler.Builder()
            .setAddressModeU(VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT).setAddressModeV(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .setMaxLod(0).build(device);

        layout = new DescriptorSetLayout.Builder()
            .addDescriptorSetLayoutBinding(0, DescriptorType.UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
            .addDescriptorSetLayoutBinding(1, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
            .addDescriptorSetLayoutBinding(2, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
            .addDescriptorSetLayoutBinding(3, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
            .build(device);
        pool = new DescriptorPool.Builder()
            .addPoolSize(DescriptorType.UNIFORM_BUFFER, F)
            .addPoolSize(DescriptorType.COMBINED_IMAGE_SAMPLER, 3 * F)
            .setMaxSets(F).build(device);
        for (int f = 0; f < F; f++) {
            DescriptorSet s = new DescriptorSet(device, pool, layout);
            s.updateDescriptorBuffer(ubo[f], UBO_FLOATS * 4, 0, 0, DescriptorType.UNIFORM_BUFFER);
            s.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(transmittanceView, clampSampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 1, DescriptorType.COMBINED_IMAGE_SAMPLER);
            s.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(multiScatterView, clampSampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 2, DescriptorType.COMBINED_IMAGE_SAMPLER);
            s.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(skyViewView[f], skyViewSampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 3, DescriptorType.COMBINED_IMAGE_SAMPLER);
            sets[f] = s;
        }
        transmittancePipeline = pipeline("shaders/atmo_transmittance.frag", lutPass, TRANSMITTANCE_W, TRANSMITTANCE_H);
        multiScatterPipeline = pipeline("shaders/atmo_multiscatter.frag", lutPass, MULTISCATTER_SIZE, MULTISCATTER_SIZE);
        skyViewPipeline = pipeline("shaders/atmo_skyview.frag", lutPass, SKYVIEW_W, SKYVIEW_H);
        statePipeline = pipeline("shaders/atmo_state.frag", statePass, STATE_W, 1);
    }

    private RenderPass colorPass(int format, int finalLayout, int outStage, int outAccess, int inStage, int inAccess) {
        return new RenderPass.Builder()
            .addColorAttachment(new RenderPass.Attachment()
                .setFormat(format).setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE).setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_STORE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE).setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED).setFinalLayout(finalLayout))
            .addSubpass(new RenderPass.Subpass(new int[]{0}, new int[]{}, RenderPass.Subpass.DepthMode.NONE))
            // previous readers (last frame's sampling / copy) finish before we overwrite
            .addDependency(new RenderPass.Dependency(VK11.VK_SUBPASS_EXTERNAL, 0, outStage | VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, outAccess,
                VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT))
            // our writes are visible to the next fragment-shader sampling / transfer
            .addDependency(new RenderPass.Dependency(0, VK11.VK_SUBPASS_EXTERNAL, VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                inStage, inAccess))
            .build(device);
    }

    private VulkanImage image(int w, int h, int format, int usage) {
        return new VulkanImage.Builder().setExtentWidth(w).setExtentHeight(h).setFormat(format).setUsage(usage).setMemoryIntent(MemoryIntent.DEVICE_LOCAL).build(allocator);
    }

    private VulkanImageView view(VulkanImage image, int format) {
        return new VulkanImageView.Builder().setImage(image.getHandle()).setFormat(format).build(device);
    }

    private VulkanFramebuffer framebuffer(RenderPass pass, VulkanImageView view, int w, int h) {
        return new VulkanFramebuffer.Builder().addAttachment(view).setRenderPass(pass.getHandle()).setWidth(w).setHeight(h).setLayers(1).build(device);
    }

    private GraphicsPipeline pipeline(String fragment, RenderPass pass, int w, int h) {
        return new GraphicsPipeline.Builder()
            .addShaderModule(ownShaderModule(device, "shaders/light.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(ownShaderModule(device, fragment, ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState())
            .setViewportState(new ViewportState()
                .addViewport(new ViewportState.Viewport(0, 0, w, h, 0.0f, 1.0f))
                .addScissors(new ViewportState.Scissor(0, 0, w, h)))
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE).setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE))
            .setDepthStencilState(new DepthStencilState().setDepthTestEnable(false).setDepthWriteEnable(false))
            .setColorBlendState(new ColorBlendState().addColorBlendAttachment(new ColorBlendState.ColorBlendAttachment(false,
                VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT)))
            .setDescriptorSetLayouts(new DescriptorSetLayout[]{layout})
            .setRenderPass(pass)
            .build(device);
    }

    /** Per-frame uniform data; written from EntityRenderData.update() after that slot's fence wait. */
    public void updateUniforms(int frame, float[] ubo20) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pp = stack.callocPointer(1);
            Vma.vmaMapMemory(allocator.getHandle(), ubo[frame].getAllocationHandle(), pp);
            FloatBuffer fb = pp.getFloatBuffer(0, UBO_FLOATS);
            for (int i = 0; i < UBO_FLOATS; i++) fb.put(i, ubo20[i]);
            Vma.vmaUnmapMemory(allocator.getHandle(), ubo[frame].getAllocationHandle());
        }
    }

    private void fullscreen(MemoryStack stack, VkCommandBuffer cb, RenderPass pass, VulkanFramebuffer fb, GraphicsPipeline pipeline, int frame) {
        VkRenderPassBeginInfo info = VkRenderPassBeginInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
            .renderPass(pass.getHandle()).framebuffer(fb.getHandle());
        info.renderArea().offset().set(0, 0);
        info.renderArea().extent().set(fb.getWidth(), fb.getHeight());
        VK11.vkCmdBeginRenderPass(cb, info, VK11.VK_SUBPASS_CONTENTS_INLINE);
        VK11.vkCmdBindPipeline(cb, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.getHandle());
        VK11.vkCmdBindDescriptorSets(cb, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.getPipelineLayout(), 0,
            stack.longs(sets[frame].getHandle()), null);
        VK11.vkCmdDraw(cb, 3, 1, 0, 0);
        VK11.vkCmdEndRenderPass(cb);
    }

    /** Builds the transmittance and multiple-scattering LUTs once (and primes the sky-view images) (blocking one-time submit). Call after updateUniforms(0, ...). */
    public void buildStaticLuts() {
        CommandPool pool = context.getCommandPool();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PrimaryCommandBuffer cb = new PrimaryCommandBuffer(device, pool);
            cb.beginRecording(stack, VK11.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            for (int f = 0; f < F; f++) VK11.vkCmdFillBuffer(cb.getCommandBuffer(), stateBuffer[f].getHandle(), 0, STATE_BYTES, 0);
            fullscreen(stack, cb.getCommandBuffer(), lutPass, transmittanceFb, transmittancePipeline, 0);
            fullscreen(stack, cb.getCommandBuffer(), lutPass, multiScatterFb, multiScatterPipeline, 0);
            // render each sky-view once so it is in SHADER_READ_ONLY_OPTIMAL even when a legacy sky mode never records the
            // per-frame passes (the shaders statically use binding sky-view in every mode; UNDEFINED would be a validation error)
            for (int f = 0; f < F; f++) fullscreen(stack, cb.getCommandBuffer(), lutPass, skyViewFb[f], skyViewPipeline, f);
            cb.endRecording();
            VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .pCommandBuffers(stack.pointers(cb.getCommandBuffer().address()));
            VK11.vkQueueSubmit(device.getGraphicsQueue(), submit, VK11.VK_NULL_HANDLE);
            VK11.vkQueueWaitIdle(device.getGraphicsQueue());
            cb.close();
        }
    }

    /** Recorded into the entity primary command buffer, before the shadow pass (EntityRenderer pre-main-pass hook). */
    public void record(MemoryStack stack, VkCommandBuffer cb, int frame) {
        VkDebug.beginLabel(cb, stack, "atmosphere", 0.4f, 0.7f, 1.0f);
        fullscreen(stack, cb, lutPass, skyViewFb[frame], skyViewPipeline, frame);
        fullscreen(stack, cb, statePass, stateFb[frame], statePipeline, frame);
        VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack)
            .imageExtent(e -> e.set(STATE_W, 1, 1));
        region.imageSubresource().aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
        // previous frames' shader reads of this slot's buffer must finish before it is overwritten
        bufferBarrier(stack, cb, frame, VK11.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_ACCESS_UNIFORM_READ_BIT, VK11.VK_PIPELINE_STAGE_TRANSFER_BIT, VK11.VK_ACCESS_TRANSFER_WRITE_BIT);
        VK11.vkCmdCopyImageToBuffer(cb, state[frame].getHandle(), VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, stateBuffer[frame].getHandle(), region);
        // GPU -> GPU: the state lands in a uniform buffer read by the vertex/fragment shaders of this same frame
        bufferBarrier(stack, cb, frame, VK11.VK_PIPELINE_STAGE_TRANSFER_BIT, VK11.VK_ACCESS_TRANSFER_WRITE_BIT,
            VK11.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT | VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK11.VK_ACCESS_UNIFORM_READ_BIT);
        VkDebug.endLabel(cb);
    }

    private void bufferBarrier(MemoryStack stack, VkCommandBuffer cb, int frame, int srcStage, int srcAccess, int dstStage, int dstAccess) {
        VkBufferMemoryBarrier.Buffer bb = VkBufferMemoryBarrier.calloc(1, stack)
            .sType(VK11.VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
            .srcAccessMask(srcAccess).dstAccessMask(dstAccess)
            .srcQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
            .buffer(stateBuffer[frame].getHandle()).offset(0).size(VK11.VK_WHOLE_SIZE);
        VK11.vkCmdPipelineBarrier(cb, srcStage, dstStage, 0, null, bb, null);
    }

    /** Uniform buffer holding this frame slot's sky state (vec4[8], see atmo_state.frag); bind at the SkyStateUBO bindings. */
    public VulkanBuffer getStateBuffer(int frame) { return stateBuffer[frame]; }

    /**
     * Debug only (-Dartemis.skyDebug=true): blocking readback of the last state this frame slot rendered (8 x rgba).
     * Slow (vkQueueWaitIdle); never call it in normal runs. The state image is left in TRANSFER_SRC_OPTIMAL by statePass.
     */
    public float[] debugReadState(int frame) {
        CommandPool pool = context.getCommandPool();
        VulkanBuffer staging = new VulkanBuffer.Builder().setLength(1).setSize(STATE_BYTES)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT).setMemoryIntent(MemoryIntent.HOST_READBACK).build(allocator);
        float[] out = new float[STATE_W * 4];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PrimaryCommandBuffer cb = new PrimaryCommandBuffer(device, pool);
            cb.beginRecording(stack, VK11.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack).imageExtent(e -> e.set(STATE_W, 1, 1));
            region.imageSubresource().aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
            VK11.vkCmdCopyImageToBuffer(cb.getCommandBuffer(), state[frame].getHandle(), VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, staging.getHandle(), region);
            cb.endRecording();
            VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .pCommandBuffers(stack.pointers(cb.getCommandBuffer().address()));
            VK11.vkQueueSubmit(device.getGraphicsQueue(), submit, VK11.VK_NULL_HANDLE);
            VK11.vkQueueWaitIdle(device.getGraphicsQueue());
            cb.close();
            PointerBuffer pp = stack.callocPointer(1);
            Vma.vmaMapMemory(allocator.getHandle(), staging.getAllocationHandle(), pp);
            pp.getFloatBuffer(0, STATE_W * 4).get(out);
            Vma.vmaUnmapMemory(allocator.getHandle(), staging.getAllocationHandle());
        }
        staging.close();
        return out;
    }

    public VulkanImageView getSkyViewView(int frame) { return skyViewView[frame]; }
    public VulkanSampler getSkyViewSampler() { return skyViewSampler; }

    private ShaderModule ownShaderModule(VulkanDevice device, String path, ShaderStageKind stageKind) {
        ShaderModule shaderModule = new ShaderModule(device, path, stageKind);
        shaderModules.add(shaderModule);
        return shaderModule;
    }

    public void close() {
        transmittancePipeline.close(); multiScatterPipeline.close();
        skyViewPipeline.close(); statePipeline.close();
        pool.close(); layout.close();
        clampSampler.close(); skyViewSampler.close();
        for (int f = 0; f < F; f++) {
            ubo[f].close(); stateBuffer[f].close();
            skyViewFb[f].close(); stateFb[f].close();
            skyViewView[f].close(); stateView[f].close();
            skyView[f].close(); state[f].close();
        }
        transmittanceFb.close(); multiScatterFb.close();
        transmittanceView.close(); multiScatterView.close();
        transmittance.close(); multiScatter.close();
        lutPass.close(); statePass.close();
        for (int i = shaderModules.size() - 1; i >= 0; i--) shaderModules.get(i).close();
    }
}
