package ca.artemis.vulkan.api.descriptor;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;

class PushConstantRangeTest {

    @Test
    void acceptsAlignedPositiveRange() {
        assertDoesNotThrow(() -> new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT, 0, 64));
    }

    @Test
    void rejectsInvalidRangeValues() {
        assertThrows(IllegalArgumentException.class, () -> new PushConstantRange(0, 0, 64));
        assertThrows(IllegalArgumentException.class, () -> new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT, -4, 64));
        assertThrows(IllegalArgumentException.class, () -> new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT, 2, 64));
        assertThrows(IllegalArgumentException.class, () -> new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new PushConstantRange(VK11.VK_SHADER_STAGE_VERTEX_BIT, 0, 6));
    }
}
