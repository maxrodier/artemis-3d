package ca.artemis.engine.render.post;

import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorPool;
import ca.artemis.vulkan.api.descriptor.DescriptorType;
import ca.artemis.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.vulkan.api.descriptor.PushConstantRange;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.framebuffer.SurfaceSupportDetails;
import ca.artemis.vulkan.api.pipeline.ColorBlendState;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.vulkan.api.pipeline.RasterizationState;
import ca.artemis.vulkan.api.pipeline.ShaderModule;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind;
import ca.artemis.vulkan.api.pipeline.VertexInputState;
import ca.artemis.vulkan.api.pipeline.ViewportState;
import ca.artemis.engine.render.vulkan.ShaderProgram;
import ca.artemis.engine.render.RenderingEngine;

/** Pipelines for the HDR post chain: bright pass, separable blur and final composite. */
public class PostShaderProgram extends ShaderProgram {

    private GraphicsPipeline brightPipeline;
    private GraphicsPipeline blurPipeline;
    private GraphicsPipeline downsamplePipeline;
    private GraphicsPipeline giSceneDownsamplePipeline;
    private GraphicsPipeline giPipeline;
    private GraphicsPipeline giBlurPipeline;
    private GraphicsPipeline giApplyPipeline;

    protected PostShaderProgram(VulkanContext context, RenderPass renderPass) {
        super(context, renderPass);
    }

    public GraphicsPipeline getBrightPipeline() {
        return brightPipeline;
    }

    public GraphicsPipeline getBlurPipeline() {
        return blurPipeline;
    }

    public GraphicsPipeline getDownsamplePipeline() {
        return downsamplePipeline;
    }

    public GraphicsPipeline getGiSceneDownsamplePipeline() {
        return giSceneDownsamplePipeline;
    }

    public GraphicsPipeline getGiPipeline() {
        return giPipeline;
    }

    public GraphicsPipeline getGiBlurPipeline() {
        return giBlurPipeline;
    }

    public GraphicsPipeline getGiApplyPipeline() {
        return giApplyPipeline;
    }

    /** The base graphics pipeline is the full-resolution composite pipeline. */
    public GraphicsPipeline getCompositePipeline() {
        return graphicsPipeline;
    }

    @Override
    public void close() throws Exception {
        VulkanDevice device = context.getDevice();
        if (brightPipeline != null) brightPipeline.close();
        if (blurPipeline != null) blurPipeline.close();
        if (downsamplePipeline != null) downsamplePipeline.close();
        if (giSceneDownsamplePipeline != null) giSceneDownsamplePipeline.close();
        if (giPipeline != null) giPipeline.close();
        if (giBlurPipeline != null) giBlurPipeline.close();
        if (giApplyPipeline != null) giApplyPipeline.close();
        super.close();
    }

    @Override
    protected DescriptorPool createDescriptorPool(VulkanDevice device) {
        return new DescriptorPool.Builder()
            .addPoolSize(DescriptorType.COMBINED_IMAGE_SAMPLER, RenderingEngine.MAX_FRAMES_IN_FLIGHT * 40)
            .addPoolSize(DescriptorType.UNIFORM_BUFFER, RenderingEngine.MAX_FRAMES_IN_FLIGHT * 8)
            .setMaxSets(RenderingEngine.MAX_FRAMES_IN_FLIGHT * 12)
            .build(device);
    }

    @Override
    protected DescriptorSetLayout[] createDescriptorSetLayouts(VulkanDevice device) {
        return new DescriptorSetLayout[] {
            // single-input passes (bright / blur)
            new DescriptorSetLayout.Builder()
                .addDescriptorSetLayoutBinding(0, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .build(device),
            // composite: scene + narrow bloom + wide bloom
            new DescriptorSetLayout.Builder()
                .addDescriptorSetLayoutBinding(0, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(1, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(2, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .build(device),
            // GI passes: primary input, filtered GI, depth, normal, albedo, camera uniforms
            new DescriptorSetLayout.Builder()
                .addDescriptorSetLayoutBinding(0, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(1, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(2, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(3, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(4, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(5, DescriptorType.UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(6, DescriptorType.UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .build(device)
        };
    }

    @Override
    protected GraphicsPipeline createGraphicsPipeline(VulkanDevice device, RenderPass renderPass) {
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        int fullW = surface.getSurfaceExtent().width();
        int fullH = surface.getSurfaceExtent().height();
        int halfW = Math.max(1, fullW / 2);
        int halfH = Math.max(1, fullH / 2);
        int quarterW = Math.max(1, halfW / 2);
        int quarterH = Math.max(1, halfH / 2);

        if (brightPipeline != null) brightPipeline.close();
        if (blurPipeline != null) blurPipeline.close();
        if (downsamplePipeline != null) downsamplePipeline.close();
        if (giSceneDownsamplePipeline != null) giSceneDownsamplePipeline.close();
        if (giPipeline != null) giPipeline.close();
        if (giBlurPipeline != null) giBlurPipeline.close();
        if (giApplyPipeline != null) giApplyPipeline.close();
        brightPipeline = buildFullscreenPipeline(device, renderPass, "shaders/post_bright.frag", descriptorSetLayouts[0], halfW, halfH);
        blurPipeline = buildFullscreenPipeline(device, renderPass, "shaders/post_blur.frag", descriptorSetLayouts[0], halfW, halfH);
        downsamplePipeline = buildFullscreenPipeline(device, renderPass, "shaders/post_downsample.frag", descriptorSetLayouts[0], quarterW, quarterH);
        giSceneDownsamplePipeline = buildFullscreenPipeline(device, renderPass, "shaders/post_downsample.frag", descriptorSetLayouts[0], halfW, halfH);
        giPipeline = buildFullscreenPipeline(device, renderPass, "shaders/post_gi.frag", descriptorSetLayouts[2], halfW, halfH);
        giBlurPipeline = buildFullscreenPipeline(device, renderPass, "shaders/post_gi_blur.frag", descriptorSetLayouts[2], halfW, halfH);
        giApplyPipeline = buildFullscreenPipeline(device, renderPass, "shaders/post_gi_apply.frag", descriptorSetLayouts[2], fullW, fullH);
        return buildFullscreenPipeline(device, renderPass, "shaders/post_composite.frag", descriptorSetLayouts[1], fullW, fullH);
    }

    private GraphicsPipeline buildFullscreenPipeline(VulkanDevice device, RenderPass renderPass, String fragmentShader,
            DescriptorSetLayout layout, int width, int height) {
        return new GraphicsPipeline.Builder()
            .addShaderModule(createShaderModule(device, "shaders/swapchain.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(createShaderModule(device, fragmentShader, ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState()
                .addBinding(new VertexInputState.VertexInputBindingDescription(0, 20, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
                    .addAttributes(0, VK11.VK_FORMAT_R32G32B32_SFLOAT, 0)
                    .addAttributes(1, VK11.VK_FORMAT_R32G32_SFLOAT, 12)))
            .setViewportState(new ViewportState()
                .addViewport(new ViewportState.Viewport(0, 0, width, height, 0.0f, 1.0f))
                .addScissors(new ViewportState.Scissor(0, 0, width, height)))
            .setRasterizationState(new RasterizationState()
                .setFrontFace(VK11.VK_FRONT_FACE_CLOCKWISE))
            .setColorBlendState(new ColorBlendState()
                .addColorBlendAttachment(new ColorBlendState.ColorBlendAttachment(false,
                    VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT |
                    VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT)))
            .setPushConstantRange(new PushConstantRange[]{
                new PushConstantRange(VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, 16)})
            .setDescriptorSetLayouts(new DescriptorSetLayout[]{layout})
            .setRenderPass(renderPass)
            .build(device);
    }
}
