package ca.artemis.vulkan.api.pipeline;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class GraphicsPipelineValidationTest {

    @Test
    void rejectsMissingShaderModulesBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new GraphicsPipeline.Builder().build(null));
    }
}
