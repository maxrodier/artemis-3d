package ca.artemis.engine.render.entity;

import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorPool;
import ca.artemis.vulkan.api.descriptor.DescriptorType;
import ca.artemis.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.framebuffer.SurfaceSupportDetails;
import ca.artemis.vulkan.api.descriptor.PushConstantRange;
import ca.artemis.vulkan.api.pipeline.ColorBlendState;
import ca.artemis.vulkan.api.pipeline.DepthStencilState;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.vulkan.api.pipeline.RasterizationState;
import ca.artemis.vulkan.api.pipeline.ShaderModule;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind;
import ca.artemis.vulkan.api.pipeline.VertexInputState;
import ca.artemis.vulkan.api.pipeline.ViewportState;
import ca.artemis.engine.render.vulkan.ShaderProgram;
import ca.artemis.engine.render.RenderConfig;

public class EntityShaderProgram extends ShaderProgram {

    public static final int MAX_DESCRIPTOR_SETS = 4096;

    protected EntityShaderProgram(VulkanContext context, RenderPass renderPass) {
        super(context, renderPass);
    }

    @Override
    protected DescriptorPool createDescriptorPool(VulkanDevice device) {
        return new DescriptorPool.Builder()
            .addPoolSize(DescriptorType.UNIFORM_BUFFER, MAX_DESCRIPTOR_SETS * 2)
            .addPoolSize(DescriptorType.COMBINED_IMAGE_SAMPLER, MAX_DESCRIPTOR_SETS * 8)
            .addPoolSize(DescriptorType.STORAGE_BUFFER, MAX_DESCRIPTOR_SETS)
            .setMaxSets(MAX_DESCRIPTOR_SETS)
            .build(device);
    }

    @Override
    protected DescriptorSetLayout[] createDescriptorSetLayouts(VulkanDevice device) {
        return new DescriptorSetLayout[] {
            new DescriptorSetLayout.Builder()
                .addDescriptorSetLayoutBinding(0, DescriptorType.UNIFORM_BUFFER, 1,
                    VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(1, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(2, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(3, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(4, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                // physically based sky: sky state (vec4[8]) and the sky-view LUT, shared by every material set
                .addDescriptorSetLayoutBinding(5, DescriptorType.UNIFORM_BUFFER, 1,
                    VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(6, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                // forward materials use the same sun shadows and authored local lights as the deferred resolve
                .addDescriptorSetLayoutBinding(7, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(8, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(9, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(10, DescriptorType.STORAGE_BUFFER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .build(device)
        };
    }

    // blend pass pipeline: identical except depth writes OFF, so translucent surfaces
    // (cobwebs, flags, hair) never cull geometry drawn after them
    private GraphicsPipeline blendPipeline;
    private GraphicsPipeline additivePipeline;

    // deferred mode only: lighting resolve pipeline (subpass 1) with its own descriptor layout + pool
    private GraphicsPipeline lightPipeline;
    private DescriptorSetLayout lightLayout;
    private DescriptorPool lightPool;

    private GraphicsPipeline particlePipeline;
    public GraphicsPipeline getParticlePipeline() { return particlePipeline; }

    // skinned character pipeline: world.vert variant with bone-palette skinning (set 1 = palette SSBO)
    private GraphicsPipeline skinnedPipeline;
    private DescriptorSetLayout skinnedLayout;
    private DescriptorPool skinnedPool;
    public GraphicsPipeline getSkinnedPipeline() { return skinnedPipeline; }
    public DescriptorSetLayout getSkinnedLayout() { return skinnedLayout; }
    public DescriptorPool getSkinnedPool() { return skinnedPool; }

    public GraphicsPipeline getLightPipeline() { return lightPipeline; }
    public DescriptorSetLayout getLightLayout() { return lightLayout; }
    public DescriptorPool getLightPool() { return lightPool; }

    public GraphicsPipeline getBlendPipeline() {
        return blendPipeline;
    }

    public GraphicsPipeline getAdditivePipeline() {
        return additivePipeline;
    }

    @Override
    public void close() throws Exception {
        VulkanDevice device = context.getDevice();
        if (blendPipeline != null) blendPipeline.close();
        if (additivePipeline != null) additivePipeline.close();
        if (lightPipeline != null) lightPipeline.close();
        if (particlePipeline != null) particlePipeline.close();
        if (skinnedPipeline != null) skinnedPipeline.close();
        if (skinnedLayout != null) skinnedLayout.close();
        if (skinnedPool != null) skinnedPool.close();
        if (lightLayout != null) lightLayout.close();
        if (lightPool != null) lightPool.close();
        super.close();
    }

    @Override
    protected GraphicsPipeline createGraphicsPipeline(VulkanDevice device, RenderPass renderPass) {
        if (RenderConfig.DEFERRED) return createDeferredPipelines(device, renderPass);
        this.blendPipeline = buildPipeline(device, renderPass, false);
        this.additivePipeline = buildPipeline(device, renderPass, false, true);
        this.skinnedPipeline = buildSkinnedPipeline(device, renderPass);
        return buildPipeline(device, renderPass, true);
    }

    private static ColorBlendState.ColorBlendAttachment noBlend() {
        return new ColorBlendState.ColorBlendAttachment(false, VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT);
    }

    /**
     * Deferred mode: subpass 0 = G-buffer fill (returned as the main pipeline), subpass 1 = lighting
     * resolve (lightPipeline), subpass 2 = forward water/blend (blendPipeline).
     */
    private GraphicsPipeline createDeferredPipelines(VulkanDevice device, RenderPass renderPass) {
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        int w = surface.getSurfaceExtent().width(), h = surface.getSurfaceExtent().height();

        if (lightLayout == null) {
            lightLayout = new DescriptorSetLayout.Builder()
                .addDescriptorSetLayoutBinding(0, DescriptorType.UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(1, DescriptorType.INPUT_ATTACHMENT, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(2, DescriptorType.INPUT_ATTACHMENT, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(3, DescriptorType.INPUT_ATTACHMENT, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(4, DescriptorType.INPUT_ATTACHMENT, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(5, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(6, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(7, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(8, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(9, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(10, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(11, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(12, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(13, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(14, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(15, DescriptorType.STORAGE_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(16, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(17, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(18, DescriptorType.UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .build(device);
            lightPool = new DescriptorPool.Builder()
                .addPoolSize(DescriptorType.UNIFORM_BUFFER, 8)
                .addPoolSize(DescriptorType.INPUT_ATTACHMENT, 32)
                .addPoolSize(DescriptorType.COMBINED_IMAGE_SAMPLER, 64)
                .addPoolSize(DescriptorType.STORAGE_BUFFER, 8)
                .setMaxSets(8)
                .build(device);
        }
        if (lightPipeline != null) lightPipeline.close();
        if (blendPipeline != null) blendPipeline.close();
        if (additivePipeline != null) additivePipeline.close();

        ViewportState vp = new ViewportState()
            .addViewport(new ViewportState.Viewport(0, 0, w, h, 0.0f, 1.0f))
            .addScissors(new ViewportState.Scissor(0, 0, w, h));

        lightPipeline = new GraphicsPipeline.Builder()
            .addShaderModule(createShaderModule(device, "shaders/light.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(createShaderModule(device, "shaders/light.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState())
            .setViewportState(vp)
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE))
            .setDepthStencilState(new DepthStencilState().setDepthTestEnable(false).setDepthWriteEnable(false))
            .setColorBlendState(new ColorBlendState().addColorBlendAttachment(noBlend()))
            .setDescriptorSetLayouts(new DescriptorSetLayout[]{lightLayout})
            .setRenderPass(renderPass)
            .setSubpass(1)
            .build(device);

        if (particlePipeline != null) particlePipeline.close();
        particlePipeline = new GraphicsPipeline.Builder()
            .addShaderModule(createShaderModule(device, "shaders/particle.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(createShaderModule(device, "shaders/particle.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState())
            .setViewportState(vp)
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE))
            .setDepthStencilState(new DepthStencilState()
                .setDepthTestEnable(true).setDepthWriteEnable(false).setDepthCompareOp(VK11.VK_COMPARE_OP_GREATER))
            .setColorBlendState(new ColorBlendState().addColorBlendAttachment(
                new ColorBlendState.ColorBlendAttachment(true, VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT)))
            .setPushConstantRange(new PushConstantRange[]{new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT, 0, 8)})
            .setDescriptorSetLayouts(descriptorSetLayouts)
            .setRenderPass(renderPass)
            .setSubpass(2)
            .build(device);

        blendPipeline = buildPipelineForSubpass(device, renderPass, 2, false, true);
        additivePipeline = buildPipelineForSubpass(device, renderPass, 2, false, true, true);
        if (skinnedPipeline != null) skinnedPipeline.close();
        this.skinnedPipeline = buildSkinnedPipeline(device, renderPass);
        return buildPipelineForSubpass(device, renderPass, 0, true, false);
    }

    /** world pipeline for a given subpass: gbuffer (3 MRT, no blend) or forward (1 colour, blend, depth read-only). */
    private GraphicsPipeline buildPipelineForSubpass(VulkanDevice device, RenderPass renderPass, int subpass, boolean depthWrite, boolean forward) {
        return buildPipelineForSubpass(device, renderPass, subpass, depthWrite, forward, false);
    }

    private GraphicsPipeline buildPipelineForSubpass(VulkanDevice device, RenderPass renderPass, int subpass, boolean depthWrite, boolean forward, boolean additive) {
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        ColorBlendState blend = new ColorBlendState();
        if (forward) {
            // HDR alpha belongs to the lighting resolve (the GI ambient-share metadata). Forward
            // coverage alpha still participates in RGB blending, but must not overwrite that metadata.
            int mask = VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT;
            blend.addColorBlendAttachment(additive
                ? new ColorBlendState.ColorBlendAttachment(true, mask, VK11.VK_BLEND_FACTOR_SRC_ALPHA, VK11.VK_BLEND_FACTOR_ONE)
                : new ColorBlendState.ColorBlendAttachment(true, mask));
        } else {
            blend.addColorBlendAttachment(noBlend()).addColorBlendAttachment(noBlend()).addColorBlendAttachment(noBlend());
        }
        return new GraphicsPipeline.Builder()
            .addShaderModule(createShaderModule(device, "shaders/world.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(createShaderModule(device, forward ? "shaders/world.frag" : "shaders/gbuffer.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState()
                .addBinding(new VertexInputState.VertexInputBindingDescription(0, 48, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
                    .addAttributes(0, VK11.VK_FORMAT_R32G32B32_SFLOAT, 0)
                    .addAttributes(1, VK11.VK_FORMAT_R32G32B32_SFLOAT, 12)
                    .addAttributes(2, VK11.VK_FORMAT_R32G32_SFLOAT, 24)
                    .addAttributes(7, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32))
                .addBinding(new VertexInputState.VertexInputBindingDescription(1, 64, VK11.VK_VERTEX_INPUT_RATE_INSTANCE)
                    .addAttributes(3, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 0)
                    .addAttributes(4, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 16)
                    .addAttributes(5, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32)
                    .addAttributes(6, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 48)))
            .setViewportState(new ViewportState()
                .addViewport(new ViewportState.Viewport(0, 0, surface.getSurfaceExtent().width(), surface.getSurfaceExtent().height(), 0.0f, 1.0f))
                .addScissors(new ViewportState.Scissor(0, 0, surface.getSurfaceExtent().width(), surface.getSurfaceExtent().height())))
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE)
                .setDepthBiasEnable(true))
            .setDepthStencilState(new DepthStencilState()
                .setDepthTestEnable(true)
                .setDepthWriteEnable(depthWrite)
                .setDepthCompareOp(VK11.VK_COMPARE_OP_GREATER))
            .setColorBlendState(blend)
            .setPushConstantRange(new PushConstantRange[]{
                new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, 36)})
            .addDynamicState(VK11.VK_DYNAMIC_STATE_DEPTH_BIAS)
            .setDescriptorSetLayouts(descriptorSetLayouts)
            .setRenderPass(renderPass)
            .setSubpass(subpass)
            .build(device);
    }

    private GraphicsPipeline buildSkinnedPipeline(VulkanDevice device, RenderPass renderPass) {
        if (skinnedLayout == null) {
            skinnedLayout = new DescriptorSetLayout.Builder()
                .addDescriptorSetLayoutBinding(0, DescriptorType.STORAGE_BUFFER, 1, VK11.VK_SHADER_STAGE_VERTEX_BIT)
                .build(device);
            skinnedPool = new DescriptorPool.Builder()
                .addPoolSize(DescriptorType.STORAGE_BUFFER, 64)
                .setMaxSets(64)
                .build(device);
        }
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        int w = surface.getSurfaceExtent().width(), h = surface.getSurfaceExtent().height();
        boolean deferred = RenderConfig.DEFERRED;
        ColorBlendState blend = new ColorBlendState();
        if (deferred) {
            blend.addColorBlendAttachment(noBlend()).addColorBlendAttachment(noBlend()).addColorBlendAttachment(noBlend());
        } else {
            blend.addColorBlendAttachment(new ColorBlendState.ColorBlendAttachment(true, VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT));
        }
        return new GraphicsPipeline.Builder()
            .addShaderModule(createShaderModule(device, "shaders/skinned.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(createShaderModule(device, deferred ? "shaders/gbuffer.frag" : "shaders/world.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState()
                .addBinding(new VertexInputState.VertexInputBindingDescription(0, 48, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
                    .addAttributes(0, VK11.VK_FORMAT_R32G32B32_SFLOAT, 0)
                    .addAttributes(1, VK11.VK_FORMAT_R32G32B32_SFLOAT, 12)
                    .addAttributes(2, VK11.VK_FORMAT_R32G32_SFLOAT, 24)
                    .addAttributes(7, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32))
                .addBinding(new VertexInputState.VertexInputBindingDescription(1, 64, VK11.VK_VERTEX_INPUT_RATE_INSTANCE)
                    .addAttributes(3, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 0)
                    .addAttributes(4, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 16)
                    .addAttributes(5, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32)
                    .addAttributes(6, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 48))
                // binding 2: bone stream, 16 bytes per vertex: 2x u8x4 indices + 2x u8x4 normalized weights
                .addBinding(new VertexInputState.VertexInputBindingDescription(2, 16, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
                    .addAttributes(8, VK11.VK_FORMAT_R8G8B8A8_UINT, 0)
                    .addAttributes(9, VK11.VK_FORMAT_R8G8B8A8_UINT, 4)
                    .addAttributes(10, VK11.VK_FORMAT_R8G8B8A8_UNORM, 8)
                    .addAttributes(11, VK11.VK_FORMAT_R8G8B8A8_UNORM, 12)))
            .setViewportState(new ViewportState()
                .addViewport(new ViewportState.Viewport(0, 0, w, h, 0.0f, 1.0f))
                .addScissors(new ViewportState.Scissor(0, 0, w, h)))
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE)
                .setDepthBiasEnable(true))
            .setDepthStencilState(new DepthStencilState()
                .setDepthTestEnable(true)
                .setDepthWriteEnable(true)
                .setDepthCompareOp(VK11.VK_COMPARE_OP_GREATER))
            .setColorBlendState(blend)
            .setPushConstantRange(new PushConstantRange[]{
                new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, 36)})
            .addDynamicState(VK11.VK_DYNAMIC_STATE_DEPTH_BIAS)
            .setDescriptorSetLayouts(new DescriptorSetLayout[]{descriptorSetLayouts[0], skinnedLayout})
            .setRenderPass(renderPass)
            .setSubpass(0)
            .build(device);
    }

    private GraphicsPipeline buildPipeline(VulkanDevice device, RenderPass renderPass, boolean depthWrite) {
        return buildPipeline(device, renderPass, depthWrite, false);
    }

    private GraphicsPipeline buildPipeline(VulkanDevice device, RenderPass renderPass, boolean depthWrite, boolean additive) {
        SurfaceSupportDetails surfaceSupportDetails = context.getSurfaceSupportDetails();
        int colourMask = VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT;

        return new GraphicsPipeline.Builder()
            .addShaderModule(createShaderModule(device, "shaders/world.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(createShaderModule(device, "shaders/world.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState()
                // binding 0: mesh vertex, pos3+norm3+uv2+color4 = 48 bytes, per-vertex
                .addBinding(new VertexInputState.VertexInputBindingDescription(0, 48, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
                    .addAttributes(0, VK11.VK_FORMAT_R32G32B32_SFLOAT, 0)
                    .addAttributes(1, VK11.VK_FORMAT_R32G32B32_SFLOAT, 12)
                    .addAttributes(2, VK11.VK_FORMAT_R32G32_SFLOAT, 24)
                    .addAttributes(7, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32))
                // binding 1: instance matrix, 4xvec4 = 64 bytes, per-instance
                .addBinding(new VertexInputState.VertexInputBindingDescription(1, 64, VK11.VK_VERTEX_INPUT_RATE_INSTANCE)
                    .addAttributes(3, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 0)
                    .addAttributes(4, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 16)
                    .addAttributes(5, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32)
                    .addAttributes(6, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 48)))
            .setViewportState(new ViewportState()
                .addViewport(new ViewportState.Viewport(0, 0, surfaceSupportDetails.getSurfaceExtent().width(), surfaceSupportDetails.getSurfaceExtent().height(), 0.0f, 1.0f))
                .addScissors(new ViewportState.Scissor(0, 0, surfaceSupportDetails.getSurfaceExtent().width(), surfaceSupportDetails.getSurfaceExtent().height())))
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE)
                .setDepthBiasEnable(true))
            .setDepthStencilState(new DepthStencilState()
                .setDepthTestEnable(true)
                .setDepthWriteEnable(depthWrite)
                .setDepthCompareOp(VK11.VK_COMPARE_OP_GREATER))
            .setColorBlendState(new ColorBlendState()
                .addColorBlendAttachment(additive
                    ? new ColorBlendState.ColorBlendAttachment(true, colourMask, VK11.VK_BLEND_FACTOR_SRC_ALPHA, VK11.VK_BLEND_FACTOR_ONE)
                    : new ColorBlendState.ColorBlendAttachment(true, colourMask)))
            .setPushConstantRange(new PushConstantRange[]{
                new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, 36)})
            .addDynamicState(VK11.VK_DYNAMIC_STATE_DEPTH_BIAS)
            .setDescriptorSetLayouts(descriptorSetLayouts)
            .setRenderPass(renderPass)
            .build(device);
    }
}
