package ca.artemis.vulkan.api.pipeline;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.pipeline.VertexInputState.VertexInputBindingDescription;

class VertexInputStateTest {

    @Test
    void acceptsDistinctBindingsAndLocations() {
        VertexInputState state = new VertexInputState();
        state.addBinding(new VertexInputBindingDescription(0, 32, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
            .addAttributes(0, VK11.VK_FORMAT_R32G32_SFLOAT, 0)
            .addAttributes(1, VK11.VK_FORMAT_R32G32_SFLOAT, 8));

        assertDoesNotThrow(state::validate);
    }

    @Test
    void rejectsDuplicateBindings() {
        VertexInputState state = new VertexInputState();
        state.addBinding(new VertexInputBindingDescription(0, 32, VK11.VK_VERTEX_INPUT_RATE_VERTEX));
        state.addBinding(new VertexInputBindingDescription(0, 32, VK11.VK_VERTEX_INPUT_RATE_VERTEX));

        assertThrows(IllegalStateException.class, state::validate);
    }

    @Test
    void rejectsDuplicateAttributeLocations() {
        VertexInputState state = new VertexInputState();
        state.addBinding(new VertexInputBindingDescription(0, 32, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
            .addAttributes(0, VK11.VK_FORMAT_R32G32_SFLOAT, 0)
            .addAttributes(0, VK11.VK_FORMAT_R32G32_SFLOAT, 8));

        assertThrows(IllegalStateException.class, state::validate);
    }

    @Test
    void rejectsUndefinedAttributeFormat() {
        VertexInputState state = new VertexInputState();
        state.addBinding(new VertexInputBindingDescription(0, 32, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
            .addAttributes(0, VK11.VK_FORMAT_UNDEFINED, 0));

        assertThrows(IllegalStateException.class, state::validate);
    }

    @Test
    void rejectsAttributesOutsideBindingStride() {
        VertexInputState state = new VertexInputState();
        state.addBinding(new VertexInputBindingDescription(0, 16, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
            .addAttributes(0, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 4));

        assertThrows(IllegalStateException.class, state::validate);
    }

    @Test
    void acceptsAttributeEndingExactlyAtBindingStride() {
        VertexInputState state = new VertexInputState();
        state.addBinding(new VertexInputBindingDescription(0, 32, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
            .addAttributes(0, VK11.VK_FORMAT_R32G32B32A32_SFLOAT, 16));

        assertDoesNotThrow(state::validate);
    }

    @Test
    void rejectsInvalidInputRateAndZeroStrideWithAttributes() {
        VertexInputState invalidRate = new VertexInputState();
        invalidRate.addBinding(new VertexInputBindingDescription(0, 16, 999));
        assertThrows(IllegalStateException.class, invalidRate::validate);

        VertexInputState zeroStride = new VertexInputState();
        zeroStride.addBinding(new VertexInputBindingDescription(0, 0, VK11.VK_VERTEX_INPUT_RATE_VERTEX)
            .addAttributes(0, VK11.VK_FORMAT_R32_SFLOAT, 0));
        assertThrows(IllegalStateException.class, zeroStride::validate);
    }

    @Test
    void rejectsInvalidConstructionValues() {
        assertThrows(IllegalArgumentException.class, () -> new VertexInputBindingDescription(-1, 32, VK11.VK_VERTEX_INPUT_RATE_VERTEX));
        assertThrows(IllegalArgumentException.class, () -> new VertexInputBindingDescription(0, -1, VK11.VK_VERTEX_INPUT_RATE_VERTEX));
    }
}
