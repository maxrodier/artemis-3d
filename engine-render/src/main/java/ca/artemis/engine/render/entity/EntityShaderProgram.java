package ca.artemis.engine.render.entity;

import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.engine.vulkan.api.context.VulkanContext;
import ca.artemis.engine.vulkan.api.context.VulkanDevice;
import ca.artemis.engine.vulkan.api.descriptor.DescriptorPool;
import ca.artemis.engine.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.engine.vulkan.api.framebuffer.RenderPass;
import ca.artemis.engine.vulkan.api.framebuffer.SurfaceSupportDetails;
import ca.artemis.engine.vulkan.api.descriptor.PushConstantRange;
import ca.artemis.engine.vulkan.api.pipeline.ColorBlendState;
import ca.artemis.engine.vulkan.api.pipeline.DepthStencilState;
import ca.artemis.engine.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.engine.vulkan.api.pipeline.RasterizationState;
import ca.artemis.engine.vulkan.api.pipeline.ShaderModule;
import ca.artemis.engine.vulkan.api.pipeline.SharderUtils.ShaderStageKind;
import ca.artemis.engine.vulkan.api.pipeline.VertexInputState;
import ca.artemis.engine.vulkan.api.pipeline.ViewportState;
import ca.artemis.engine.vulkan.core.ShaderProgram;
import ca.artemis.engine.render.RenderConfig;

public class EntityShaderProgram extends ShaderProgram {

    public static final int MAX_DESCRIPTOR_SETS = 4096;

    protected EntityShaderProgram(VulkanContext context, RenderPass renderPass) {
        super(context, renderPass);
    }

    @Override
    protected DescriptorPool createDescriptorPool(VulkanDevice device) {
        return new DescriptorPool.Builder()
            .addPoolSize(VK11.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, MAX_DESCRIPTOR_SETS * 2)
            .addPoolSize(VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, MAX_DESCRIPTOR_SETS * 5)
            .setMaxSets(MAX_DESCRIPTOR_SETS)
            .build(device);
    }

    @Override
    protected DescriptorSetLayout[] createDescriptorSetLayouts(VulkanDevice device) {
        return new DescriptorSetLayout[] {
            new DescriptorSetLayout.Builder()
                .addDescriptorSetLayoutBinding(0, VK11.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1,
                    VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(1, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(2, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(3, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(4, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                // physically based sky: sky state (vec4[8]) and the sky-view LUT, shared by every material set
                .addDescriptorSetLayoutBinding(5, VK11.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1,
                    VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(6, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .build(device)
        };
    }

    // blend pass pipeline: identical except depth writes OFF, so translucent surfaces
    // (cobwebs, flags, hair) never cull geometry drawn after them
    private GraphicsPipeline blendPipeline;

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

    @Override
    public void close() throws Exception {
        VulkanDevice device = context.getDevice();
        if (blendPipeline != null) blendPipeline.destroy(device);
        if (lightPipeline != null) lightPipeline.destroy(device);
        if (particlePipeline != null) particlePipeline.destroy(device);
        if (skinnedPipeline != null) skinnedPipeline.destroy(device);
        if (skinnedLayout != null) skinnedLayout.destroy(device);
        if (skinnedPool != null) skinnedPool.destroy(device);
        if (lightLayout != null) lightLayout.destroy(device);
        super.close();
    }

    @Override
    protected GraphicsPipeline createGraphicsPipeline(VulkanDevice device, RenderPass renderPass) {
        if (RenderConfig.DEFERRED) return createDeferredPipelines(device, renderPass);
        this.blendPipeline = buildPipeline(device, renderPass, false);
        this.skinnedPipeline = buildSkinnedPipeline(device, renderPass);
        return buildPipeline(device, renderPass, true);
    }

    private static ColorBlendState.ColorBlendAttachement noBlend() {
        return new ColorBlendState.ColorBlendAttachement(false, VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT);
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
                .addDescriptorSetLayoutBinding(0, VK11.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(1, VK11.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(2, VK11.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(3, VK11.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(4, VK11.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(5, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(6, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(7, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(8, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(9, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(10, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(11, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(12, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(13, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(14, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(15, VK11.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(16, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(17, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(18, VK11.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .build(device);
            lightPool = new DescriptorPool.Builder()
                .addPoolSize(VK11.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, 8)
                .addPoolSize(VK11.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT, 32)
                .addPoolSize(VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, 64)
                .addPoolSize(VK11.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 8)
                .setMaxSets(8)
                .build(device);
        }
        if (lightPipeline != null) lightPipeline.destroy(device);
        if (blendPipeline != null) blendPipeline.destroy(device);

        ViewportState vp = new ViewportState()
            .addViewport(new ViewportState.Viewport(0, 0, w, h, 0.0f, 1.0f))
            .addScissors(new ViewportState.Scissor(0, 0, w, h));

        lightPipeline = new GraphicsPipeline.Builder()
            .addShaderModule(new ShaderModule(device, "shaders/light.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(new ShaderModule(device, "shaders/light.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState())
            .setViewportState(vp)
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE))
            .setDepthStencilState(new DepthStencilState().setDepthTestEnable(false).setDepthWriteEnable(false))
            .setColorBlendState(new ColorBlendState().addColorBlendAttachement(noBlend()))
            .setDescriptorSetLayouts(new DescriptorSetLayout[]{lightLayout})
            .setRenderPass(renderPass)
            .setSubpass(1)
            .build(device);

        if (particlePipeline != null) particlePipeline.destroy(device);
        particlePipeline = new GraphicsPipeline.Builder()
            .addShaderModule(new ShaderModule(device, "shaders/particle.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(new ShaderModule(device, "shaders/particle.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState())
            .setViewportState(vp)
            .setRasterizationState(new RasterizationState()
                .setCullMode(VK11.VK_CULL_MODE_NONE)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE))
            .setDepthStencilState(new DepthStencilState()
                .setDepthTestEnable(true).setDepthWriteEnable(false).setDepthCompareOp(VK11.VK_COMPARE_OP_LESS))
            .setColorBlendState(new ColorBlendState().addColorBlendAttachement(
                new ColorBlendState.ColorBlendAttachement(true, VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT)))
            .setPushConstantRange(new PushConstantRange[]{new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT, 0, 8)})
            .setDescriptorSetLayouts(descriptorSetLayouts)
            .setRenderPass(renderPass)
            .setSubpass(2)
            .build(device);

        blendPipeline = buildPipelineForSubpass(device, renderPass, 2, false, true);
        this.skinnedPipeline = buildSkinnedPipeline(device, renderPass);
        return buildPipelineForSubpass(device, renderPass, 0, true, false);
    }

    /** world pipeline for a given subpass: gbuffer (3 MRT, no blend) or forward (1 colour, blend, depth read-only). */
    private GraphicsPipeline buildPipelineForSubpass(VulkanDevice device, RenderPass renderPass, int subpass, boolean depthWrite, boolean forward) {
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        ColorBlendState blend = new ColorBlendState();
        if (forward) {
            blend.addColorBlendAttachement(new ColorBlendState.ColorBlendAttachement(true, VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT));
        } else {
            blend.addColorBlendAttachement(noBlend()).addColorBlendAttachement(noBlend()).addColorBlendAttachement(noBlend());
        }
        return new GraphicsPipeline.Builder()
            .addShaderModule(new ShaderModule(device, "shaders/world.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(new ShaderModule(device, forward ? "shaders/world.frag" : "shaders/gbuffer.frag", ShaderStageKind.FRAGMENT_SHADER))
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
                .setDepthCompareOp(VK11.VK_COMPARE_OP_LESS))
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
                .addDescriptorSetLayoutBinding(0, VK11.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK11.VK_SHADER_STAGE_VERTEX_BIT)
                .build(device);
            skinnedPool = new DescriptorPool.Builder()
                .addPoolSize(VK11.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 64)
                .setMaxSets(64)
                .build(device);
        }
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        int w = surface.getSurfaceExtent().width(), h = surface.getSurfaceExtent().height();
        boolean deferred = RenderConfig.DEFERRED;
        ColorBlendState blend = new ColorBlendState();
        if (deferred) {
            blend.addColorBlendAttachement(noBlend()).addColorBlendAttachement(noBlend()).addColorBlendAttachement(noBlend());
        } else {
            blend.addColorBlendAttachement(new ColorBlendState.ColorBlendAttachement(true, VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT));
        }
        return new GraphicsPipeline.Builder()
            .addShaderModule(new ShaderModule(device, "shaders/skinned.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(new ShaderModule(device, deferred ? "shaders/gbuffer.frag" : "shaders/world.frag", ShaderStageKind.FRAGMENT_SHADER))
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
                .setDepthCompareOp(VK11.VK_COMPARE_OP_LESS))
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
        SurfaceSupportDetails surfaceSupportDetails = context.getSurfaceSupportDetails();

        return new GraphicsPipeline.Builder()
            .addShaderModule(new ShaderModule(device, "shaders/world.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(new ShaderModule(device, "shaders/world.frag", ShaderStageKind.FRAGMENT_SHADER))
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
                .setDepthCompareOp(VK11.VK_COMPARE_OP_LESS))
            .setColorBlendState(new ColorBlendState()
                .addColorBlendAttachement(new ColorBlendState.ColorBlendAttachement(true, VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT | VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT)))
            .setPushConstantRange(new PushConstantRange[]{
                new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, 36)})
            .addDynamicState(VK11.VK_DYNAMIC_STATE_DEPTH_BIAS)
            .setDescriptorSetLayouts(descriptorSetLayouts)
            .setRenderPass(renderPass)
            .build(device);
    }
}
