package ca.artemis.vulkan.api.pipeline;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.vulkan.api.descriptor.PushConstantRange;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Graphics pipeline, its pipeline layout, and the shader modules used to create it.
 * <p>
 * This wrapper does not take ownership of shader modules passed to the builder. Destroying the pipeline destroys the
 * pipeline layout and pipeline only; shader-module ownership remains with their creator.
 */
public class GraphicsPipeline extends NativeResource {

    private final VulkanDevice device;
    private final long handle;
    private final long pipelineLayout;

    private GraphicsPipeline(VulkanDevice device, long handle, long pipelineLayout) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = handle;
        this.pipelineLayout = pipelineLayout;
    }

    /**
     * Destroys the pipeline layout and graphics pipeline.
     * <p>
     * Shader modules are not owned by this object. Their creators remain responsible for closing them; they may be
     * closed after pipeline creation because Vulkan copies the required module state into the pipeline.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyPipeline(device.getHandle(), handle, null);
        VK11.vkDestroyPipelineLayout(device.getHandle(), pipelineLayout, null);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    public long getPipelineLayout() {
        requireOpen();
        return pipelineLayout;
    }

    /**
     * Builder for a complete fixed-function and shader-stage graphics pipeline.
     * <p>
     * Required state is validated before any native pipeline object is created. If pipeline creation fails after the
     * pipeline layout is created, the layout is destroyed before the failure is propagated.
     */
    public static class Builder extends SingleUseBuilder {

        private final List<ShaderModule> shaderModules = new ArrayList<>();
        private VertexInputState vertexInputState = new VertexInputState();
        private InputAssemblyState inputAssemblyState = new InputAssemblyState();
        private TessellationState tessellationState = new TessellationState();
        private ViewportState viewportState = new ViewportState();
        private RasterizationState rasterizationState = new RasterizationState();
        private MultisampleState multisampleState = new MultisampleState();
        private DepthStencilState depthStencilState = new DepthStencilState();
        private ColorBlendState colorBlendState = new ColorBlendState();
        private final List<Integer> dynamicStates = new ArrayList<>();
        private DescriptorSetLayout[] descriptorSetLayouts = {};
        private PushConstantRange[] pushConstantRanges = {};
        private RenderPass renderPass;
        private int subpass;

        private VkPipelineShaderStageCreateInfo.Buffer buildShaderStageCreateInfo(MemoryStack stack) {
            ByteBuffer pMain = stack.UTF8("main");
            VkPipelineShaderStageCreateInfo.Buffer pShaderStages = VkPipelineShaderStageCreateInfo.calloc(shaderModules.size(), stack);
            for(int i = 0; i < shaderModules.size(); i++) {
                ShaderModule shaderModule = shaderModules.get(i);
                pShaderStages.get(i)
                    .sType(VK11.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(shaderModule.getShaderStageKind().getStage())
                    .module(shaderModule.getHandle())
                    .pName(pMain);
            }

            return pShaderStages;
        }

        private VkPipelineDynamicStateCreateInfo buildDynamicStateCreateInfo(MemoryStack stack) {
            IntBuffer pDynamicStates = dynamicStates.size() == 0 ? null : stack.callocInt(dynamicStates.size());
            for(int i = 0; i < dynamicStates.size(); i++) {
                pDynamicStates.put(i, dynamicStates.get(i));
            }

            return VkPipelineDynamicStateCreateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                .pDynamicStates(pDynamicStates);
        }

        private long createPipelineLayout(VulkanDevice device, MemoryStack stack) {
            LongBuffer pSetLayouts = descriptorSetLayouts.length == 0 ? null : stack.callocLong(descriptorSetLayouts.length);
            for(int i = 0; i < descriptorSetLayouts.length; i++) {
                pSetLayouts.put(i, descriptorSetLayouts[i].getHandle());
            }

            VkPushConstantRange.Buffer pPushConstantRanges = pushConstantRanges.length == 0 ? null : VkPushConstantRange.calloc(pushConstantRanges.length, stack);
            for(int i = 0; i < pushConstantRanges.length; i++) {
                pPushConstantRanges.get(i)
                    .stageFlags(pushConstantRanges[i].getStageFlags())
                    .offset(pushConstantRanges[i].getOffset())
                    .size(pushConstantRanges[i].getSize());
            }

            VkPipelineLayoutCreateInfo pPipelineLayoutCreateInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                .pSetLayouts(pSetLayouts)
                .pPushConstantRanges(pPushConstantRanges);

            LongBuffer pPipelineLayout = stack.callocLong(1);
            int result = VK11.vkCreatePipelineLayout(device.getHandle(), pPipelineLayoutCreateInfo, null, pPipelineLayout);
            VulkanResult.check(result, "create pipeline layout");

            return pPipelineLayout.get(0);
        }

        /**
         * Creates the graphics pipeline and pipeline layout.
         *
         * @param device logical device used for creation
         * @return the constructed pipeline wrapper
         * @throws IllegalStateException if required or mutually inconsistent state is missing
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public GraphicsPipeline build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");
            validateDeviceLimits(device);

            try(MemoryStack stack = MemoryStack.stackPush()) {
                long pipelineLayout = createPipelineLayout(device, stack);
                try {
                    boolean usesTessellation = inputAssemblyState.getTopology() == VK11.VK_PRIMITIVE_TOPOLOGY_PATCH_LIST;

                    VkGraphicsPipelineCreateInfo.Buffer pCreateInfos = VkGraphicsPipelineCreateInfo.calloc(1, stack);
                    pCreateInfos.get(0)
                        .sType(VK11.VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                        .pStages(buildShaderStageCreateInfo(stack))
                        .pVertexInputState(vertexInputState.buildVertexInputStateCreateInfo(stack))
                        .pInputAssemblyState(inputAssemblyState.buildInputAssemblyStateCreateInfo(stack))
                        .pTessellationState(usesTessellation ? tessellationState.buildTessellationStateCreateInfo(stack) : null)
                        .pViewportState(viewportState.buildViewportStateCreateInfo(stack))
                        .pRasterizationState(rasterizationState.buildRasterizationStateCreateInfo(stack))
                        .pMultisampleState(multisampleState.buildMultisampleStateCreateInfo(stack))
                        .pDepthStencilState(depthStencilState.buildDepthStencilStateCreateInfo(stack))
                        .pColorBlendState(colorBlendState.buildColorBlendStateCreateInfo(stack))
                        .pDynamicState(buildDynamicStateCreateInfo(stack))
                        .layout(pipelineLayout)
                        .renderPass(renderPass.getHandle())
                        .subpass(subpass);

                    LongBuffer pPipelines = stack.callocLong(1);
                    int result = VK11.vkCreateGraphicsPipelines(device.getHandle(), VK11.VK_NULL_HANDLE, pCreateInfos, null, pPipelines);
                    VulkanResult.check(result, "create graphics pipeline");

                    return new GraphicsPipeline(device, pPipelines.get(0), pipelineLayout);
                } catch(RuntimeException | Error e) {
                    VK11.vkDestroyPipelineLayout(device.getHandle(), pipelineLayout, null);
                    throw e;
                }
            }
        }

        private void validate() {
            if(shaderModules.isEmpty()) {
                throw new IllegalStateException("Graphics pipeline requires at least one shader module");
            }
            if(shaderModules.stream().anyMatch(Objects::isNull)) {
                throw new IllegalStateException("Graphics pipeline shader modules must not contain null");
            }
            Set<Integer> shaderStages = new HashSet<>();
            for(ShaderModule shaderModule : shaderModules) {
                int stage = shaderModule.getShaderStageKind().getStage();
                if(!shaderStages.add(stage)) {
                    throw new IllegalStateException("Graphics pipeline contains duplicate shader stage: " + stage);
                }
            }
            if(renderPass == null) {
                throw new IllegalStateException("Graphics pipeline render pass must be set");
            }
            if(subpass < 0) {
                throw new IllegalStateException("Graphics pipeline subpass must not be negative");
            }
            if(subpass >= renderPass.getSubpassCount()) {
                throw new IllegalStateException("Graphics pipeline subpass " + subpass
                    + " is outside the render-pass subpass count " + renderPass.getSubpassCount());
            }
            requireState(vertexInputState, "vertex input state");
            requireState(inputAssemblyState, "input assembly state");
            requireState(tessellationState, "tessellation state");
            requireState(viewportState, "viewport state");
            requireState(rasterizationState, "rasterization state");
            requireState(multisampleState, "multisample state");
            requireState(depthStencilState, "depth stencil state");
            requireState(colorBlendState, "color blend state");

            if(shaderModules.stream().noneMatch(shaderModule -> shaderModule.getShaderStageKind() == ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind.VERTEX_SHADER)) {
                throw new IllegalStateException("Graphics pipeline requires a vertex shader stage");
            }
            vertexInputState.validate();
            colorBlendState.validate();
            if(renderPass.getColorAttachmentCount() == 0) {
                throw new IllegalStateException("Graphics pipeline currently requires at least one color attachment in subpass zero");
            }
            if(renderPass.getColorAttachmentCount() != colorBlendState.getAttachmentCount()) {
                throw new IllegalStateException("Color blend attachment count must match the render-pass color attachment count");
            }
            viewportState.validate(
                dynamicStates.contains(VK11.VK_DYNAMIC_STATE_VIEWPORT),
                dynamicStates.contains(VK11.VK_DYNAMIC_STATE_SCISSOR)
            );

            if(inputAssemblyState.getTopology() == VK11.VK_PRIMITIVE_TOPOLOGY_PATCH_LIST) {
                tessellationState.validate();
            }

            Set<Integer> uniqueDynamicStates = new HashSet<>(dynamicStates);
            if(uniqueDynamicStates.size() != dynamicStates.size()) {
                throw new IllegalStateException("Graphics pipeline contains duplicate dynamic states");
            }
            validatePushConstantRangeOverlap();
            validatePipelineLayoutState();
        }

        private void validatePushConstantRangeOverlap() {
            for(int i = 0; i < pushConstantRanges.length; i++) {
                PushConstantRange left = pushConstantRanges[i];
                for(int j = i + 1; j < pushConstantRanges.length; j++) {
                    PushConstantRange right = pushConstantRanges[j];
                    if((left.getStageFlags() & right.getStageFlags()) != 0
                        && (long)left.getOffset() < (long)right.getOffset() + right.getSize()
                        && (long)right.getOffset() < (long)left.getOffset() + left.getSize()) {
                        throw new IllegalStateException("Graphics pipeline push constant ranges overlap for the same shader stage");
                    }
                }
            }
        }

        private void validateDeviceLimits(VulkanDevice device) {
            for(PushConstantRange pushConstantRange : pushConstantRanges) {
                long end = (long)pushConstantRange.getOffset() + pushConstantRange.getSize();
                if(end > device.getMaxPushConstantsSize()) {
                    throw new IllegalStateException("Push constant range exceeds the device maxPushConstantsSize limit");
                }
            }
        }

        private void validatePipelineLayoutState() {
            for(DescriptorSetLayout descriptorSetLayout : descriptorSetLayouts) {
                if(descriptorSetLayout == null) {
                    throw new IllegalStateException("Graphics pipeline descriptor set layouts must not contain null");
                }
            }
            for(PushConstantRange pushConstantRange : pushConstantRanges) {
                if(pushConstantRange == null) {
                    throw new IllegalStateException("Graphics pipeline push constant ranges must not contain null");
                }
                if(pushConstantRange.getStageFlags() == 0) {
                    throw new IllegalStateException("Push constant range stage flags must not be zero");
                }
                if(pushConstantRange.getOffset() < 0 || pushConstantRange.getOffset() % 4 != 0) {
                    throw new IllegalStateException("Push constant range offset must be non-negative and aligned to 4 bytes");
                }
                if(pushConstantRange.getSize() <= 0 || pushConstantRange.getSize() % 4 != 0) {
                    throw new IllegalStateException("Push constant range size must be positive and aligned to 4 bytes");
                }
            }
        }

        private static void requireState(Object state, String name) {
            if(state == null) {
                throw new IllegalStateException("Graphics pipeline " + name + " must not be null");
            }
        }

        public Builder addShaderModule(ShaderModule shaderModule) {
            validateNotConsumed();
            this.shaderModules.add(Objects.requireNonNull(shaderModule, "shaderModule"));
            return this;
        }

        public Builder setVertexInputState(VertexInputState vertexInputState) {
            validateNotConsumed();
            this.vertexInputState = Objects.requireNonNull(vertexInputState, "vertexInputState");
            return this;
        }

        public Builder setInputAssemblyState(InputAssemblyState inputAssemblyState) {
            validateNotConsumed();
            this.inputAssemblyState = Objects.requireNonNull(inputAssemblyState, "inputAssemblyState");
            return this;
        }

        public Builder setTessellationState(TessellationState tessellationState) {
            validateNotConsumed();
            this.tessellationState = Objects.requireNonNull(tessellationState, "tessellationState");
            return this;
        }

        public Builder setViewportState(ViewportState viewportState) {
            validateNotConsumed();
            this.viewportState = Objects.requireNonNull(viewportState, "viewportState");
            return this;
        }

        public Builder setRasterizationState(RasterizationState rasterizationState) {
            validateNotConsumed();
            this.rasterizationState = Objects.requireNonNull(rasterizationState, "rasterizationState");
            return this;
        }

        public Builder setDepthStencilState(DepthStencilState depthStencilState) {
            validateNotConsumed();
            this.depthStencilState = Objects.requireNonNull(depthStencilState, "depthStencilState");
            return this;
        }

        public Builder setColorBlendState(ColorBlendState colorBlendState) {
            validateNotConsumed();
            this.colorBlendState = Objects.requireNonNull(colorBlendState, "colorBlendState");
            return this;
        }

        public Builder addDynamicState(int dynamicState) {
            validateNotConsumed();
            this.dynamicStates.add(dynamicState);
            return this;
        }

        public Builder setDescriptorSetLayouts(DescriptorSetLayout[] descriptorSetLayouts) {
            validateNotConsumed();
            this.descriptorSetLayouts = Objects.requireNonNull(descriptorSetLayouts, "descriptorSetLayouts").clone();
            return this;
        }

        public Builder setPushConstantRange(PushConstantRange[] pushConstantRanges) {
            validateNotConsumed();
            this.pushConstantRanges = Objects.requireNonNull(pushConstantRanges, "pushConstantRanges").clone();
            return this;
        }

        public Builder setRenderPass(RenderPass renderPass) {
            validateNotConsumed();
            this.renderPass = Objects.requireNonNull(renderPass, "renderPass");
            return this;
        }

        public Builder setSubpass(int subpass) {
            validateNotConsumed();
            if(subpass < 0) {
                throw new IllegalArgumentException("Subpass must not be negative");
            }
            this.subpass = subpass;
            return this;
        }
    }
}
