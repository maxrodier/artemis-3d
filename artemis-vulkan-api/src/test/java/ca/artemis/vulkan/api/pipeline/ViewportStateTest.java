package ca.artemis.vulkan.api.pipeline;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import ca.artemis.vulkan.api.pipeline.ViewportState.Scissor;
import ca.artemis.vulkan.api.pipeline.ViewportState.Viewport;

class ViewportStateTest {

    @Test
    void rejectsMissingViewportAndScissorCounts() {
        assertThrows(IllegalStateException.class, () -> new ViewportState().validate(false, false));
    }

    @Test
    void acceptsDynamicViewportAndScissorCounts() {
        ViewportState state = new ViewportState()
            .setViewportCount(1)
            .setScissorCount(1);

        assertDoesNotThrow(() -> state.validate(true, true));
    }

    @Test
    void acceptsMatchingStaticViewportAndScissor() {
        ViewportState state = new ViewportState()
            .addViewport(new Viewport(0, 0, 800, 600, 0.0f, 1.0f))
            .addScissors(new Scissor(0, 0, 800, 600));

        assertDoesNotThrow(() -> state.validate(false, false));
    }

    @Test
    void rejectsMismatchedStaticViewportAndScissor() {
        ViewportState missingScissor = new ViewportState()
            .addViewport(new Viewport(0, 0, 800, 600, 0.0f, 1.0f));

        assertThrows(IllegalStateException.class, () -> missingScissor.validate(false, false));
    }

    @Test
    void rejectsInvalidViewportAndScissorDimensions() {
        assertThrows(IllegalArgumentException.class, () -> new Viewport(0, 0, 0, 600, 0.0f, 1.0f));
        assertThrows(IllegalArgumentException.class, () -> new Scissor(0, 0, 800, 0));
    }
}
