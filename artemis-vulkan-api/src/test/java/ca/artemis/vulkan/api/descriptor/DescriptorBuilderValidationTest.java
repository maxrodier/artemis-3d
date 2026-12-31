package ca.artemis.vulkan.api.descriptor;

import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;

class DescriptorBuilderValidationTest {

    @Test
    void descriptorPoolRejectsMissingConfigurationBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new DescriptorPool.Builder().build(null));
    }

    @Test
    void descriptorSetLayoutRejectsMissingBindingsBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new DescriptorSetLayout.Builder().build(null));
    }

    @Test
    void descriptorSetLayoutRejectsDuplicateBindingsBeforeVulkan() {
        DescriptorSetLayout.Builder builder = new DescriptorSetLayout.Builder()
            .addDescriptorSetLayoutBinding(0, DescriptorType.UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_VERTEX_BIT)
            .addDescriptorSetLayoutBinding(0, DescriptorType.UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_VERTEX_BIT);

        assertThrows(IllegalStateException.class, () -> builder.build(null));
    }

    @Test
    void descriptorSetLayoutRejectsInvalidBindingValuesImmediately() {
        assertThrows(IllegalArgumentException.class,
            () -> new DescriptorSetLayout.Builder().addDescriptorSetLayoutBinding(-1, DescriptorType.UNIFORM_BUFFER, 1, VK11.VK_SHADER_STAGE_VERTEX_BIT));
        assertThrows(IllegalArgumentException.class,
            () -> new DescriptorSetLayout.Builder().addDescriptorSetLayoutBinding(0, DescriptorType.UNIFORM_BUFFER, 0, VK11.VK_SHADER_STAGE_VERTEX_BIT));
        assertThrows(IllegalArgumentException.class,
            () -> new DescriptorSetLayout.Builder().addDescriptorSetLayoutBinding(0, DescriptorType.UNIFORM_BUFFER, 1, 0));
    }
}
