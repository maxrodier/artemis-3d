package ca.artemis.vulkan.api.context;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;

class VulkanDeviceFeatureRequirementTest {

    @Test
    void supportCheckAndEnableActionUseExplicitFeatureOnly() {
        VulkanDeviceFeatureRequirement anisotropy = VulkanDeviceFeatureRequirement.of(
            "samplerAnisotropy",
            features -> features.samplerAnisotropy(),
            features -> features.samplerAnisotropy(true)
        );

        try(MemoryStack stack = MemoryStack.stackPush()) {
            VulkanDeviceFeatures features = VulkanDeviceFeatures.writable(stack);
            assertFalse(anisotropy.isSupported(features));
            features.getCoreFeatures().samplerAnisotropy(true);
            assertTrue(anisotropy.isSupported(features));

            VulkanDeviceFeatures enabled = VulkanDeviceFeatures.writable(stack);
            anisotropy.enable(enabled);
            assertTrue(enabled.getCoreFeatures().samplerAnisotropy());
            assertFalse(enabled.getCoreFeatures().geometryShader());
        }
    }

    @Test
    void rejectsBlankFeatureName() {
        assertThrows(IllegalArgumentException.class, () -> VulkanDeviceFeatureRequirement.of(
            " ",
            features -> true,
            features -> { }
        ));
    }
}
