package ca.artemis.vulkan.api.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;

class ColorBlendStateTest {

    @Test
    void writesConventionalAlphaBlendFactorsByDefault() {
        ColorBlendState state = new ColorBlendState()
            .addColorBlendAttachment(new ColorBlendState.ColorBlendAttachment(true, 0xf));

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineColorBlendStateCreateInfo info = state.buildColorBlendStateCreateInfo(stack);
            assertEquals(1, info.attachmentCount());
            assertTrue(info.pAttachments().get(0).blendEnable());
            assertEquals(VK11.VK_BLEND_FACTOR_SRC_ALPHA, info.pAttachments().get(0).srcColorBlendFactor());
            assertEquals(VK11.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA, info.pAttachments().get(0).dstColorBlendFactor());
        }
    }

    @Test
    void writesExplicitAdditiveColourFactors() {
        ColorBlendState state = new ColorBlendState()
            .addColorBlendAttachment(new ColorBlendState.ColorBlendAttachment(true, 0xf,
                VK11.VK_BLEND_FACTOR_SRC_ALPHA, VK11.VK_BLEND_FACTOR_ONE));

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineColorBlendStateCreateInfo info = state.buildColorBlendStateCreateInfo(stack);
            assertEquals(VK11.VK_BLEND_FACTOR_SRC_ALPHA, info.pAttachments().get(0).srcColorBlendFactor());
            assertEquals(VK11.VK_BLEND_FACTOR_ONE, info.pAttachments().get(0).dstColorBlendFactor());
            assertEquals(VK11.VK_BLEND_OP_ADD, info.pAttachments().get(0).colorBlendOp());
        }
    }
}
