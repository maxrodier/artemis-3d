package ca.artemis.vulkan.api.descriptor;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;

import org.junit.jupiter.api.Test;

class DescriptorTypeTest {

    @Test
    void bufferTypesUseBufferPayloads() {
        assertTrue(DescriptorType.UNIFORM_BUFFER.usesBufferInfo());
        assertTrue(DescriptorType.STORAGE_BUFFER.usesBufferInfo());
        assertTrue(DescriptorType.UNIFORM_BUFFER_DYNAMIC.usesBufferInfo());
        assertTrue(DescriptorType.STORAGE_BUFFER_DYNAMIC.usesBufferInfo());
        assertFalse(DescriptorType.UNIFORM_BUFFER.usesImageInfo());
    }

    @Test
    void combinedImageSamplerRequiresImageViewAndSampler() {
        assertTrue(DescriptorType.COMBINED_IMAGE_SAMPLER.usesImageInfo());
        assertTrue(DescriptorType.COMBINED_IMAGE_SAMPLER.requiresImageView());
        assertTrue(DescriptorType.COMBINED_IMAGE_SAMPLER.requiresSampler());
    }

    @Test
    void imageOnlyTypesRejectSamplerComponent() {
        assertTrue(DescriptorType.SAMPLED_IMAGE.requiresImageView());
        assertFalse(DescriptorType.SAMPLED_IMAGE.requiresSampler());
        assertFalse(DescriptorType.SAMPLED_IMAGE.permitsSampler());
        assertTrue(DescriptorType.STORAGE_IMAGE.requiresImageView());
        assertFalse(DescriptorType.INPUT_ATTACHMENT.permitsSampler());
    }

    @Test
    void samplerOnlyTypeRejectsImageViewComponent() {
        assertTrue(DescriptorType.SAMPLER.requiresSampler());
        assertFalse(DescriptorType.SAMPLER.requiresImageView());
        assertFalse(DescriptorType.SAMPLER.permitsImageView());
    }


    @Test
    void imageDescriptorRejectsCompletelyEmptyComponents() {
        assertThrows(IllegalArgumentException.class,
            () -> new DescriptorSet.ImageDescriptor(Optional.empty(), Optional.empty(), 0));
    }

    @Test
    void texelBufferTypesAreClassifiedButNotYetWritable() {
        assertFalse(DescriptorType.UNIFORM_TEXEL_BUFFER.isWriteSupported());
        assertFalse(DescriptorType.STORAGE_TEXEL_BUFFER.isWriteSupported());
        assertFalse(DescriptorType.UNIFORM_TEXEL_BUFFER.usesBufferInfo());
        assertFalse(DescriptorType.UNIFORM_TEXEL_BUFFER.usesImageInfo());
    }
}
