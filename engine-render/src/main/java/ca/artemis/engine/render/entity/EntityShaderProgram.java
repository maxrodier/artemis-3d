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
import ca.artemis.engine.render.scene.InstanceLayout;

public class EntityShaderProgram extends ShaderProgram {

    /** Fixed bindless capacity per material texture channel. Validated against all relevant sampler/image/resource limits. */
    public static final int MATERIAL_TEXTURE_CAPACITY = 4096;
    private static final int MAX_DESCRIPTOR_SETS = 16;

    protected EntityShaderProgram(VulkanContext context, RenderPass renderPass) {
        validateDescriptorLimits(context);
        super(context, renderPass);
    }

    /**
     * Validates the exact static descriptor layouts below before pipeline construction.
     * Combined image samplers count against both sampler and sampled-image limits; every
     * descriptor also counts against the per-stage resource total.
     */
    private static void validateDescriptorLimits(VulkanContext context) {
        var limits = context.getPhysicalDevice().getProperties().limits();

        int worldCombined = MATERIAL_TEXTURE_CAPACITY * 4 + 5;
        int worldFragmentResources = worldCombined + 3;
        require(limits.maxPerStageDescriptorSamplers(), worldCombined, "fragment samplers (world)");
        require(limits.maxPerStageDescriptorSampledImages(), worldCombined, "fragment sampled images (world)");
        require(limits.maxPerStageDescriptorUniformBuffers(), 2, "fragment uniform buffers (world)");
        require(limits.maxPerStageDescriptorStorageBuffers(), 1, "fragment storage buffers (world)");
        require(limits.maxPerStageResources(), worldFragmentResources, "fragment descriptor resources (world)");
        require(limits.maxPerStageDescriptorUniformBuffers(), 2, "vertex uniform buffers (world)");
        require(limits.maxPerStageResources(), 2, "vertex descriptor resources (world)");
        require(limits.maxDescriptorSetSamplers(), worldCombined, "descriptor-set samplers (world)");
        require(limits.maxDescriptorSetSampledImages(), worldCombined, "descriptor-set sampled images (world)");
        require(limits.maxDescriptorSetUniformBuffers(), 2, "descriptor-set uniform buffers (world)");
        require(limits.maxDescriptorSetStorageBuffers(), 1, "descriptor-set storage buffers (world)");

        int lightCombined = 12;
        int lightResources = lightCombined + 4 + 2 + 1;
        require(limits.maxPerStageDescriptorSamplers(), lightCombined, "fragment samplers (lighting)");
        require(limits.maxPerStageDescriptorSampledImages(), lightCombined, "fragment sampled images (lighting)");
        require(limits.maxPerStageDescriptorUniformBuffers(), 2, "fragment uniform buffers (lighting)");
        require(limits.maxPerStageDescriptorStorageBuffers(), 1, "fragment storage buffers (lighting)");
        require(limits.maxPerStageDescriptorInputAttachments(), 4, "fragment input attachments (lighting)");
        require(limits.maxPerStageResources(), lightResources, "fragment descriptor resources (lighting)");
        require(limits.maxDescriptorSetSamplers(), lightCombined, "descriptor-set samplers (lighting)");
        require(limits.maxDescriptorSetSampledImages(), lightCombined, "descriptor-set sampled images (lighting)");
        require(limits.maxDescriptorSetUniformBuffers(), 2, "descriptor-set uniform buffers (lighting)");
        require(limits.maxDescriptorSetStorageBuffers(), 1, "descriptor-set storage buffers (lighting)");
        require(limits.maxDescriptorSetInputAttachments(), 4, "descriptor-set input attachments (lighting)");
    }

    private static void require(int available, int required, String description) {
        if (available < required) {
            throw new IllegalStateException("Device supports only " + available + " " + description
                + "; the deferred world renderer requires " + required);
        }
    }

    @Override
    protected DescriptorPool createDescriptorPool(VulkanDevice device) {
        return new DescriptorPool.Builder()
            .addPoolSize(DescriptorType.UNIFORM_BUFFER, MAX_DESCRIPTOR_SETS * 2)
            .addPoolSize(DescriptorType.COMBINED_IMAGE_SAMPLER,
                (MATERIAL_TEXTURE_CAPACITY * 4 + 10) * MAX_DESCRIPTOR_SETS)
            .addPoolSize(DescriptorType.STORAGE_BUFFER, MAX_DESCRIPTOR_SETS)
            .addPoolSize(DescriptorType.INPUT_ATTACHMENT, MAX_DESCRIPTOR_SETS)
            .setMaxSets(MAX_DESCRIPTOR_SETS)
            .build(device);
    }

    @Override
    protected DescriptorSetLayout[] createDescriptorSetLayouts(VulkanDevice device) {
        return new DescriptorSetLayout[] {
            new DescriptorSetLayout.Builder()
                .addDescriptorSetLayoutBinding(0, DescriptorType.UNIFORM_BUFFER, 1,
                    VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(1, DescriptorType.COMBINED_IMAGE_SAMPLER, MATERIAL_TEXTURE_CAPACITY,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(2, DescriptorType.COMBINED_IMAGE_SAMPLER, MATERIAL_TEXTURE_CAPACITY,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(3, DescriptorType.COMBINED_IMAGE_SAMPLER, MATERIAL_TEXTURE_CAPACITY,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .addDescriptorSetLayoutBinding(4, DescriptorType.COMBINED_IMAGE_SAMPLER, MATERIAL_TEXTURE_CAPACITY,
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
                // binary high-detail landscape coverage mask for low-poly backdrop handoff
                .addDescriptorSetLayoutBinding(11, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                // fourth sun cascade (the first three are bindings 7-9)
                .addDescriptorSetLayoutBinding(12, DescriptorType.COMBINED_IMAGE_SAMPLER, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                // scene depth behind forward water (forward subpass only)
                .addDescriptorSetLayoutBinding(13, DescriptorType.INPUT_ATTACHMENT, 1,
                    VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
                .build(device)
        };
    }

    // Thin vegetation/cards remain two-sided in the G-buffer; solid static architecture uses
    // the main back-face-culled pipeline so hidden underside sheets cannot occlude their top sheets.
    private GraphicsPipeline twoSidedPipeline;

    // blend pass pipeline: identical except depth writes OFF, so translucent surfaces
    // (cobwebs, flags, hair) never cull geometry drawn after them
    private GraphicsPipeline blendPipeline;
    private GraphicsPipeline additivePipeline;

    // lighting resolve pipeline (subpass 1) with its own descriptor layout + pool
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

    public GraphicsPipeline getTwoSidedPipeline() {
        return twoSidedPipeline;
    }

    public GraphicsPipeline getBlendPipeline() {
        return blendPipeline;
    }

    public GraphicsPipeline getAdditivePipeline() {
        return additivePipeline;
    }

    @Override
    public void close() throws Exception {
        VulkanDevice device = context.getDevice();
        if (twoSidedPipeline != null) twoSidedPipeline.close();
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
        return createDeferredPipelines(device, renderPass);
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
                .addDescriptorSetLayoutBinding(19, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT)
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
        if (twoSidedPipeline != null) twoSidedPipeline.close();
        twoSidedPipeline = buildPipelineForSubpass(device, renderPass, 0, true, false, false, VK11.VK_CULL_MODE_NONE);
        if (skinnedPipeline != null) skinnedPipeline.close();
        this.skinnedPipeline = buildSkinnedPipeline(device, renderPass);
        return buildPipelineForSubpass(device, renderPass, 0, true, false);
    }

    /** world pipeline for a given subpass: gbuffer (3 MRT, no blend) or forward (1 colour, blend, depth read-only). */
    private GraphicsPipeline buildPipelineForSubpass(VulkanDevice device, RenderPass renderPass, int subpass, boolean depthWrite, boolean forward) {
        return buildPipelineForSubpass(device, renderPass, subpass, depthWrite, forward, false);
    }

    private GraphicsPipeline buildPipelineForSubpass(VulkanDevice device, RenderPass renderPass, int subpass, boolean depthWrite, boolean forward, boolean additive) {
        return buildPipelineForSubpass(device, renderPass, subpass, depthWrite, forward, additive,
            subpass == 0 ? VK11.VK_CULL_MODE_BACK_BIT : VK11.VK_CULL_MODE_NONE);
    }

    private GraphicsPipeline buildPipelineForSubpass(VulkanDevice device, RenderPass renderPass, int subpass, boolean depthWrite, boolean forward, boolean additive, int cullMode) {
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
                .addBinding(new VertexInputState.VertexInputBindingDescription(1, InstanceLayout.GPU_INSTANCE_BYTES, VK11.VK_VERTEX_INPUT_RATE_INSTANCE)
                    .addAttributes(3, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 0)
                    .addAttributes(4, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 16)
                    .addAttributes(5, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32)
                    .addAttributes(6, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 48)
                    .addAttributes(8, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 64)))
            .setViewportState(new ViewportState()
                .addViewport(new ViewportState.Viewport(0, 0, surface.getSurfaceExtent().width(), surface.getSurfaceExtent().height(), 0.0f, 1.0f))
                .addScissors(new ViewportState.Scissor(0, 0, surface.getSurfaceExtent().width(), surface.getSurfaceExtent().height())))
            .setRasterizationState(new RasterizationState()
                // Gothic's static world rasterizes one-sided (the original world visual
                // uses D3DCULL_CW). This is load-bearing for stacked thatch sheets:
                // downward-facing underside cards sit centimetres above some top sheets
                // and must not win the depth test from outside. Keep the forward/blend
                // pass two-sided for foliage, cloth, cobwebs and water.
                .setCullMode(cullMode)
                .setFrontFace(VK11.VK_FRONT_FACE_COUNTER_CLOCKWISE)
                .setDepthBiasEnable(true))
            .setDepthStencilState(new DepthStencilState()
                .setDepthTestEnable(true)
                .setDepthWriteEnable(depthWrite)
                .setDepthCompareOp(VK11.VK_COMPARE_OP_GREATER))
            .setColorBlendState(blend)
            .setPushConstantRange(new PushConstantRange[]{
                new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, 44)})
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
        ColorBlendState blend = new ColorBlendState()
            .addColorBlendAttachment(noBlend()).addColorBlendAttachment(noBlend()).addColorBlendAttachment(noBlend());
        return new GraphicsPipeline.Builder()
            .addShaderModule(createShaderModule(device, "shaders/skinned.vert", ShaderStageKind.VERTEX_SHADER))
            .addShaderModule(createShaderModule(device, "shaders/gbuffer.frag", ShaderStageKind.FRAGMENT_SHADER))
            .setVertexInputState(new VertexInputState()
                .addBinding(new VertexInputState.VertexInputBindingDescription(0, 48, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
                    .addAttributes(0, VK11.VK_FORMAT_R32G32B32_SFLOAT, 0)
                    .addAttributes(1, VK11.VK_FORMAT_R32G32B32_SFLOAT, 12)
                    .addAttributes(2, VK11.VK_FORMAT_R32G32_SFLOAT, 24)
                    .addAttributes(7, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 32))
                .addBinding(new VertexInputState.VertexInputBindingDescription(1, InstanceLayout.GPU_INSTANCE_BYTES, VK11.VK_VERTEX_INPUT_RATE_INSTANCE)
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
                new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, 44)})
            .addDynamicState(VK11.VK_DYNAMIC_STATE_DEPTH_BIAS)
            .setDescriptorSetLayouts(new DescriptorSetLayout[]{descriptorSetLayouts[0], skinnedLayout})
            .setRenderPass(renderPass)
            .setSubpass(0)
            .build(device);
    }

}
