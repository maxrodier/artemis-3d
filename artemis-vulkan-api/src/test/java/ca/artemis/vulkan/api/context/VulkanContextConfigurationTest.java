package ca.artemis.vulkan.api.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.KHRSwapchain;

class VulkanContextConfigurationTest {

    @Test
    void windowedConfigurationRequiresSwapchainByDefault() {
        VulkanContextConfiguration configuration = VulkanContextConfiguration.builder().build();

        assertTrue(configuration.getRequiredDeviceExtensions().contains(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME));
        assertEquals("Artemis 2D", configuration.getApplicationName());
    }

    @Test
    void rejectsBlankNamesAndExtensions() {
        assertThrows(IllegalArgumentException.class, () -> VulkanContextConfiguration.builder().applicationName(" "));
        assertThrows(IllegalArgumentException.class, () -> VulkanContextConfiguration.builder().requireDeviceExtension(""));
        assertThrows(IllegalArgumentException.class, () -> VulkanContextConfiguration.builder().requiredDeviceName(" "));
    }

    @Test
    void contextBuilderCanExposeImmutableConfiguration() {
        VulkanContextConfiguration configuration = VulkanContext.builder(1)
            .applicationName("Test App")
            .validationEnabled(true)
            .optionalDeviceExtension("VK_EXT_example")
            .buildConfiguration();

        assertEquals("Test App", configuration.getApplicationName());
        assertTrue(configuration.isValidationEnabled());
        assertTrue(configuration.getOptionalDeviceExtensions().contains("VK_EXT_example"));
    }

    @Test
    void contextBuilderRejectsZeroWindowHandle() {
        assertThrows(IllegalArgumentException.class, () -> VulkanContext.builder(0));
    }
    @Test
    void configurationBuilderIsSingleUse() {
        VulkanContextConfiguration.Builder builder = VulkanContextConfiguration.builder()
            .applicationName("Single Use Test");

        VulkanContextConfiguration configuration = builder.build();

        assertEquals("Single Use Test", configuration.getApplicationName());
        assertThrows(IllegalStateException.class, builder::build);
        assertThrows(IllegalStateException.class, () -> builder.validationEnabled(true));
    }

    @Test
    void contextBuilderConfigurationBuildIsTerminal() {
        var builder = VulkanContext.builder(1);

        builder.buildConfiguration();

        assertThrows(IllegalStateException.class, builder::buildConfiguration);
        assertThrows(IllegalStateException.class, () -> builder.applicationName("Too Late"));
    }

}
