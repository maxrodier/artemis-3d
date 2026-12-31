package ca.artemis.vulkan.api.descriptor;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;

class DescriptorWriteValidatorTest {

    @Test
    void acceptsMatchingPayloadKinds() {
        assertDoesNotThrow(() -> DescriptorWriteValidator.validatePayloadType(
            DescriptorType.UNIFORM_BUFFER, DescriptorWriteValidator.WritePayload.BUFFER));
        assertDoesNotThrow(() -> DescriptorWriteValidator.validatePayloadType(
            DescriptorType.COMBINED_IMAGE_SAMPLER, DescriptorWriteValidator.WritePayload.IMAGE));
    }

    @Test
    void rejectsMismatchedPayloadKindsBeforeVulkan() {
        assertThrows(IllegalArgumentException.class, () -> DescriptorWriteValidator.validatePayloadType(
            DescriptorType.COMBINED_IMAGE_SAMPLER, DescriptorWriteValidator.WritePayload.BUFFER));
        assertThrows(IllegalArgumentException.class, () -> DescriptorWriteValidator.validatePayloadType(
            DescriptorType.UNIFORM_BUFFER, DescriptorWriteValidator.WritePayload.IMAGE));
    }

    @Test
    void rejectsUnsupportedTexelBufferWritesBeforeVulkan() {
        assertThrows(IllegalArgumentException.class, () -> DescriptorWriteValidator.validatePayloadType(
            DescriptorType.UNIFORM_TEXEL_BUFFER, DescriptorWriteValidator.WritePayload.BUFFER));
    }

    @Test
    void validatesImageAndSamplerComponentCombinations() {
        assertDoesNotThrow(() -> DescriptorWriteValidator.validateImageComponents(
            DescriptorType.COMBINED_IMAGE_SAMPLER, true, true, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        assertThrows(IllegalArgumentException.class, () -> DescriptorWriteValidator.validateImageComponents(
            DescriptorType.COMBINED_IMAGE_SAMPLER, true, false, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        assertThrows(IllegalArgumentException.class, () -> DescriptorWriteValidator.validateImageComponents(
            DescriptorType.COMBINED_IMAGE_SAMPLER, false, true, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        assertThrows(IllegalArgumentException.class, () -> DescriptorWriteValidator.validateImageComponents(
            DescriptorType.SAMPLED_IMAGE, true, true, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        assertThrows(IllegalArgumentException.class, () -> DescriptorWriteValidator.validateImageComponents(
            DescriptorType.SAMPLER, true, true, VK11.VK_IMAGE_LAYOUT_UNDEFINED));
        assertDoesNotThrow(() -> DescriptorWriteValidator.validateImageComponents(
            DescriptorType.SAMPLER, false, true, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
    }
}
