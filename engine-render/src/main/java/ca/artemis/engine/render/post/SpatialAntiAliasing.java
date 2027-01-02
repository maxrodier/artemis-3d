package ca.artemis.engine.render.post;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkClearValue;

import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.vulkan.api.commands.PrimaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorPool;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.vulkan.api.descriptor.DescriptorType;
import ca.artemis.vulkan.api.descriptor.PushConstantRange;
import ca.artemis.vulkan.api.framebuffer.FramebufferObject;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.vulkan.api.pipeline.ColorBlendState;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.vulkan.api.pipeline.RasterizationState;
import ca.artemis.vulkan.api.pipeline.ShaderModule;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind;
import ca.artemis.vulkan.api.pipeline.VertexInputState;
import ca.artemis.vulkan.api.pipeline.ViewportState;

/**
 * Spatial anti-aliasing of one color image into another, as a chain of fullscreen passes. The input holds linear
 * color and must be in SHADER_READ_ONLY layout; the output is left in the final layout of its render pass.
 */
public abstract class SpatialAntiAliasing implements AutoCloseable {

    private static final int MAX_PASSES = 3;
    private static final int MAX_INPUTS = 3;
    private static final int PUSH_STAGES = VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT;

    protected final VulkanContext context;
    protected RenderPass outputRenderPass;
    private final VulkanSampler sampler;
    private final List<Pass> passes = new ArrayList<>();
    private DescriptorPool descriptorPool;

    /**
     * @param mode {@code off}, {@code fxaa} or {@code smaa}
     * @return the stage, or null for {@code off}
     */
    public static SpatialAntiAliasing create(String mode, VulkanContext context) {
        return switch (mode) {
            case "off" -> null;
            case "fxaa" -> new FxaaAntiAliasing(context);
            case "smaa" -> new SmaaAntiAliasing(context);
            default -> throw new IllegalArgumentException("artemis.aa must be off, fxaa or smaa, not " + mode);
        };
    }

    protected SpatialAntiAliasing(VulkanContext context) {
        this.context = context;
        this.sampler = new VulkanSampler.Builder()
            .setAddressModeU(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .setAddressModeV(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .setAddressModeW(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .build(context.getDevice());
    }

    /**
     * Binds a new pair of same-sized images and rebuilds everything that depends on them. Must be called before the
     * first {@link #record}, and only while the device is not using this stage.
     *
     * @param outputRenderPass render pass of the output framebuffers
     */
    public void resize(FramebufferObject input, FramebufferObject output, RenderPass outputRenderPass) {
        release();
        this.outputRenderPass = outputRenderPass;
        descriptorPool = new DescriptorPool.Builder()
            .addPoolSize(DescriptorType.COMBINED_IMAGE_SAMPLER, RenderingEngine.MAX_FRAMES_IN_FLIGHT * MAX_PASSES * MAX_INPUTS)
            .setMaxSets(RenderingEngine.MAX_FRAMES_IN_FLIGHT * MAX_PASSES)
            .build(context.getDevice());
        createPasses(input, output);
    }

    /** Adds the passes, in execution order, with {@link #addPass}. */
    protected abstract void createPasses(FramebufferObject input, FramebufferObject output);

    /** Releases the size-dependent resources. */
    protected void release() {
        for (Pass pass : passes) {
            pass.pipeline.close();
            pass.layout.close();
        }
        passes.clear();
        if (descriptorPool != null) descriptorPool.close();
        descriptorPool = null;
    }

    /**
     * @param vertexShader fullscreen-triangle vertex shader resource
     * @param inputs per-frame image view of sampler binding 0, 1, ...
     */
    @SafeVarargs
    protected final void addPass(RenderPass renderPass, FramebufferObject target, String vertexShader, String fragmentShader,
            IntFunction<VulkanImageView>... inputs) {
        VulkanDevice device = context.getDevice();
        DescriptorSetLayout.Builder layoutBuilder = new DescriptorSetLayout.Builder();
        for (int binding = 0; binding < inputs.length; binding++) {
            layoutBuilder.addDescriptorSetLayoutBinding(binding, DescriptorType.COMBINED_IMAGE_SAMPLER, 1, VK11.VK_SHADER_STAGE_FRAGMENT_BIT);
        }
        DescriptorSetLayout layout = layoutBuilder.build(device);

        DescriptorSet[] sets = new DescriptorSet[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
        for (int frame = 0; frame < sets.length; frame++) {
            sets[frame] = new DescriptorSet(device, descriptorPool, layout);
            for (int binding = 0; binding < inputs.length; binding++) {
                sets[frame].updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(inputs[binding].apply(frame),
                    sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), binding, DescriptorType.COMBINED_IMAGE_SAMPLER);
            }
        }

        int width = target.getFramebuffer(0).getWidth();
        int height = target.getFramebuffer(0).getHeight();
        try (ShaderModule vertex = new ShaderModule(device, vertexShader, ShaderStageKind.VERTEX_SHADER);
                ShaderModule fragment = new ShaderModule(device, fragmentShader, ShaderStageKind.FRAGMENT_SHADER)) {
            GraphicsPipeline pipeline = new GraphicsPipeline.Builder()
                .addShaderModule(vertex)
                .addShaderModule(fragment)
                .setVertexInputState(new VertexInputState())
                .setViewportState(new ViewportState()
                    .addViewport(new ViewportState.Viewport(0, 0, width, height, 0.0f, 1.0f))
                    .addScissors(new ViewportState.Scissor(0, 0, width, height)))
                .setRasterizationState(new RasterizationState().setCullMode(VK11.VK_CULL_MODE_NONE))
                .setColorBlendState(new ColorBlendState()
                    .addColorBlendAttachment(new ColorBlendState.ColorBlendAttachment(false,
                        VK11.VK_COLOR_COMPONENT_R_BIT | VK11.VK_COLOR_COMPONENT_G_BIT |
                        VK11.VK_COLOR_COMPONENT_B_BIT | VK11.VK_COLOR_COMPONENT_A_BIT)))
                .setPushConstantRange(new PushConstantRange[]{new PushConstantRange(PUSH_STAGES, 0, 16)})
                .setDescriptorSetLayouts(new DescriptorSetLayout[]{layout})
                .setRenderPass(renderPass)
                .build(device);
            passes.add(new Pass(renderPass, target, pipeline, layout, sets));
        }
    }

    public void record(PrimaryCommandBuffer commandBuffer, MemoryStack stack, int frameIndex) {
        // transparent black: the SMAA edge pass discards most pixels
        VkClearValue.Buffer clear = VkClearValue.calloc(1, stack);
        for (Pass pass : passes) {
            PostRenderer.barrier(commandBuffer.getCommandBuffer(), stack,
                VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);
            VulkanFramebuffer framebuffer = pass.target.getFramebuffer(frameIndex);
            int width = framebuffer.getWidth();
            int height = framebuffer.getHeight();
            commandBuffer.beginRenderPassCmd(stack, pass.renderPass.getHandle(), framebuffer.getHandle(), width, height,
                clear, VK11.VK_SUBPASS_CONTENTS_INLINE);
            commandBuffer.bindPipelineCmd(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, pass.pipeline);
            commandBuffer.bindDescriptorSetsCmd(stack, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, pass.pipeline.getPipelineLayout(), pass.sets[frameIndex]);
            VK11.vkCmdPushConstants(commandBuffer.getCommandBuffer(), pass.pipeline.getPipelineLayout(), PUSH_STAGES, 0,
                stack.floats(1.0f / width, 1.0f / height, width, height));
            VK11.vkCmdDraw(commandBuffer.getCommandBuffer(), 3, 1, 0, 0);
            commandBuffer.endRenderPassCmd();
        }
    }

    @Override
    public void close() throws Exception {
        release();
        sampler.close();
    }

    private record Pass(RenderPass renderPass, FramebufferObject target, GraphicsPipeline pipeline,
            DescriptorSetLayout layout, DescriptorSet[] sets) {
    }
}
