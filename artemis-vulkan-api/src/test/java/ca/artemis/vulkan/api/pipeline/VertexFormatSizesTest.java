package ca.artemis.vulkan.api.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;

class VertexFormatSizesTest {

    @Test
    void reportsCommonFloatVectorSizes() {
        assertEquals(4, VertexFormatSizes.byteSize(VK11.VK_FORMAT_R32_SFLOAT));
        assertEquals(8, VertexFormatSizes.byteSize(VK11.VK_FORMAT_R32G32_SFLOAT));
        assertEquals(12, VertexFormatSizes.byteSize(VK11.VK_FORMAT_R32G32B32_SFLOAT));
        assertEquals(16, VertexFormatSizes.byteSize(VK11.VK_FORMAT_R32G32B32A32_SFLOAT));
    }

    @Test
    void returnsMinusOneForUnknownFormats() {
        assertEquals(-1, VertexFormatSizes.byteSize(VK11.VK_FORMAT_BC1_RGBA_UNORM_BLOCK));
    }
}
