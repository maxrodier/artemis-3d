package ca.artemis.vulkan.api.framebuffer;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class FramebufferBuilderValidationTest {

    @Test
    void renderPassBuilderRejectsMissingAttachmentsBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new RenderPass.Builder().build(null));
    }

    @Test
    void framebufferObjectBuilderRejectsMissingConfigurationBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new FramebufferObject.Builder().build(null, null));
    }

    @Test
    void swapchainBuilderRejectsMissingConfigurationBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new Swapchain.Builder().build(null));
    }
}
