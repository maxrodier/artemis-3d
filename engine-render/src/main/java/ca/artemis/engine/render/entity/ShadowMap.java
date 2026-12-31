package ca.artemis.engine.render.entity;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;

import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.vulkan.api.descriptor.PushConstantRange;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.vulkan.api.pipeline.ColorBlendState;
import ca.artemis.vulkan.api.pipeline.DepthStencilState;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.vulkan.api.pipeline.RasterizationState;
import ca.artemis.vulkan.api.pipeline.ShaderModule;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind;
import ca.artemis.vulkan.api.pipeline.VertexInputState;
import ca.artemis.vulkan.api.pipeline.ViewportState;

/**
 * Cascaded sun shadow maps: one D32 depth image per (frame in flight, cascade), a depth-only
 * render pass and the caster pipeline. Rendered before the entity pass; sampled by light.frag.
 */
public class ShadowMap implements AutoCloseable {

    public static final int CASCADES = 3;
    public static final int SIZE = Integer.getInteger("artemis.shadowSize", 2048);
    public static final int DEPTH_FORMAT = VK11.VK_FORMAT_D32_SFLOAT;
    /** push constants: mat4 lightVP + alpha reference and material graph mode */
    public static final int PUSH_BYTES = 72;

    private final RenderPass renderPass;
    private final VulkanImage[][] images = new VulkanImage[ca.artemis.engine.render.RenderingEngine.MAX_FRAMES_IN_FLIGHT][CASCADES];
    private final VulkanImageView[][] views = new VulkanImageView[ca.artemis.engine.render.RenderingEngine.MAX_FRAMES_IN_FLIGHT][CASCADES];
    private final VulkanFramebuffer[][] framebuffers = new VulkanFramebuffer[ca.artemis.engine.render.RenderingEngine.MAX_FRAMES_IN_FLIGHT][CASCADES];
    private final GraphicsPipeline pipeline;
    private final java.util.List<ShaderModule> shaderModules = new java.util.ArrayList<>();

    public ShadowMap(VulkanDevice device, VulkanMemoryAllocator allocator, DescriptorSetLayout materialLayout) {
        renderPass = new RenderPass.Builder()
            .setDepthAttachment(new RenderPass.Attachment()
                .setFormat(DEPTH_FORMAT)
                .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_CLEAR)
                .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_STORE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
                .setFinalLayout(VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL))
            .addSubpass(new RenderPass.Subpass(new int[]{}, new int[]{}, RenderPass.Subpass.DepthMode.READ_WRITE))
            .addDependency(new RenderPass.Dependency(VK11.VK_SUBPASS_EXTERNAL, 0,
                VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK11.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT, VK11.VK_ACCESS_SHADER_READ_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                VK11.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK11.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT,
                VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT))
            .addDependency(new RenderPass.Dependency(0, VK11.VK_SUBPASS_EXTERNAL,
                VK11.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT, VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, VK11.VK_ACCESS_SHADER_READ_BIT))
            .build(device);

        for (int f = 0; f < images.length; f++) {
            for (int c = 0; c < CASCADES; c++) {
                images[f][c] = new VulkanImage.Builder()
                    .setExtentWidth(SIZE).setExtentHeight(SIZE).setFormat(DEPTH_FORMAT)
                    .setUsage(VK11.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
                    .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                    .build(allocator);
                views[f][c] = new VulkanImageView.Builder()
                    .setImage(images[f][c].getHandle()).setFormat(DEPTH_FORMAT)
                    .setAspectMask(VK11.VK_IMAGE_ASPECT_DEPTH_BIT)
                    .build(device);
                framebuffers[f][c] = new VulkanFramebuffer.Builder()
                    .addAttachment(views[f][c]).setRenderPass(renderPass.getHandle())
                    .setWidth(SIZE).setHeight(SIZE).setLayers(1)
                    .build(device);
            }
        }

        pipeline = new GraphicsPipeline.Builder()
            .addShaderModule(ownShaderModule(device, "shaders/shadow.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(ownShaderModule(device, "shaders/shadow.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState()
                .addBinding(new VertexInputState.VertexInputBindingDescription(0, 48, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
                    .addAttributes(0, VK11.VK_FORMAT_R32G32B32_SFLOAT, 0)
                    .addAttributes(2, VK11.VK_FORMAT_R32G32_SFLOAT, 24)
                    .addAttributes(7, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32))
                .addBinding(new VertexInputState.VertexInputBindingDescription(1, 64, VK11.VK_VERTEX_INPUT_RATE_INSTANCE)
                    .addAttributes(3, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 0)
                    .addAttributes(4, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 16)
                    .addAttributes(5, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32)
                    .addAttributes(6, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 48)))
            .setViewportState(new ViewportState()
                .addViewport(new ViewportState.Viewport(0, 0, SIZE, SIZE, 0.0f, 1.0f))
                .addScissors(new ViewportState.Scissor(0, 0, SIZE, SIZE)))
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE)
                .setDepthBiasEnable(true))
            .setDepthStencilState(new DepthStencilState()
                .setDepthTestEnable(true).setDepthWriteEnable(true).setDepthCompareOp(VK11.VK_COMPARE_OP_LESS))
            .setColorBlendState(new ColorBlendState())
            .setPushConstantRange(new PushConstantRange[]{
                new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, PUSH_BYTES)})
            .addDynamicState(VK11.VK_DYNAMIC_STATE_DEPTH_BIAS)
            .setDescriptorSetLayouts(new DescriptorSetLayout[]{materialLayout})
            .setRenderPass(renderPass)
            .build(device);
    }

    public GraphicsPipeline getPipeline() { return pipeline; }

    public VulkanImageView getDepthView(int frame, int cascade) { return views[frame][cascade]; }

    public void beginPass(MemoryStack stack, VkCommandBuffer cb, int frame, int cascade) {
        VkClearValue.Buffer clear = VkClearValue.calloc(1, stack);
        clear.get(0).depthStencil().depth(1.0f);
        VkRenderPassBeginInfo info = VkRenderPassBeginInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO)
            .renderPass(renderPass.getHandle())
            .framebuffer(framebuffers[frame][cascade].getHandle())
            .pClearValues(clear);
        info.renderArea().offset().set(0, 0);
        info.renderArea().extent().set(SIZE, SIZE);
        VK11.vkCmdBeginRenderPass(cb, info, VK11.VK_SUBPASS_CONTENTS_INLINE);
    }

    public void endPass(VkCommandBuffer cb) {
        VK11.vkCmdEndRenderPass(cb);
    }

    private ShaderModule ownShaderModule(VulkanDevice device, String path, ShaderStageKind stageKind) {
        ShaderModule shaderModule = new ShaderModule(device, path, stageKind);
        shaderModules.add(shaderModule);
        return shaderModule;
    }

    public void close() {
        pipeline.close();
        for (int i = shaderModules.size() - 1; i >= 0; i--) shaderModules.get(i).close();
        for (int f = 0; f < images.length; f++) {
            for (int c = 0; c < CASCADES; c++) {
                framebuffers[f][c].close();
                views[f][c].close();
                images[f][c].close();
            }
        }
        renderPass.close();
    }
}
