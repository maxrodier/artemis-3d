package ca.artemis.vulkan.api.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;

/**
 * Fixed-function color-blending state for graphics-pipeline creation.
 * <p>
 * The state is mutable until it is consumed by pipeline construction. Zero attachments are valid for depth-only subpasses;
 * the graphics pipeline validates the count against the selected render-pass subpass.
 */
public class ColorBlendState {
    
    private List<ColorBlendAttachment> colorBlendAttachments = new ArrayList<>();

    /**
     * Writes this state into LWJGL pipeline-creation memory.
     *
     * @param stack memory stack receiving the native structures
     * @return populated color-blend state create-info
     * @throws IllegalStateException if no color-blend attachment is configured
     */
    public VkPipelineColorBlendStateCreateInfo buildColorBlendStateCreateInfo(MemoryStack stack) {
        validate();
        VkPipelineColorBlendAttachmentState.Buffer pAttachments = VkPipelineColorBlendAttachmentState.calloc(colorBlendAttachments.size(), stack);
        for(int i = 0; i < colorBlendAttachments.size(); i++) {
            ColorBlendAttachment colorBlendAttachment = colorBlendAttachments.get(i);
            pAttachments.get(i)
                .blendEnable(colorBlendAttachment.blendEnable)
                .srcColorBlendFactor(colorBlendAttachment.srcColorBlendFactor)
                .dstColorBlendFactor(colorBlendAttachment.dstColorBlendFactor)
                .colorBlendOp(colorBlendAttachment.colorBlendOp)
                .srcAlphaBlendFactor(colorBlendAttachment.srcAlphaBlendFactor)
                .dstAlphaBlendFactor(colorBlendAttachment.dstAlphaBlendFactor)
                .alphaBlendOp(colorBlendAttachment.alphaBlendOp)
                .colorWriteMask(colorBlendAttachment.colorWriteMask);
        }

        return VkPipelineColorBlendStateCreateInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
            .pAttachments(pAttachments);
    }

    /**
     * Validates the state before pipeline creation.
     *
     * @throws IllegalStateException if a null attachment is present
     */
    public void validate() {
        if(colorBlendAttachments.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalStateException("Color blend attachments must not contain null");
        }
    }

    public ColorBlendState addColorBlendAttachment(ColorBlendAttachment colorBlendAttachment) {
        this.colorBlendAttachments.add(Objects.requireNonNull(colorBlendAttachment, "colorBlendAttachment"));
        return this;
    }

    /**
     * Returns the number of configured color-blend attachments.
     *
     * @return color blend attachment count
     */
    public int getAttachmentCount() {
        return colorBlendAttachments.size();
    }

    /**
     * Blend configuration for one color attachment.
     */
    public static class ColorBlendAttachment {
        private boolean blendEnable;
        private int colorWriteMask;
        private int srcColorBlendFactor = VK11.VK_BLEND_FACTOR_SRC_ALPHA;
        private int dstColorBlendFactor = VK11.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        private int colorBlendOp = VK11.VK_BLEND_OP_ADD;
        private int srcAlphaBlendFactor = VK11.VK_BLEND_FACTOR_ONE;
        private int dstAlphaBlendFactor = VK11.VK_BLEND_FACTOR_ZERO;
        private int alphaBlendOp = VK11.VK_BLEND_OP_ADD;

        public ColorBlendAttachment(boolean blendEnable, int colorWriteMask) {
            this.blendEnable = blendEnable;
            this.colorWriteMask = colorWriteMask;
        }

        /** Colour blend with explicit source/destination colour factors and the conventional alpha-write factors. */
        public ColorBlendAttachment(boolean blendEnable, int colorWriteMask, int srcColorBlendFactor, int dstColorBlendFactor) {
            this(blendEnable, colorWriteMask);
            this.srcColorBlendFactor = srcColorBlendFactor;
            this.dstColorBlendFactor = dstColorBlendFactor;
        }
    }
}
