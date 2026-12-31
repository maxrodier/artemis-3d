package ca.artemis.vulkan.api.memory;

import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

class VulkanBuilderValidationTest {

    @Test
    void bufferBuilderRejectsIncompleteConfigurationBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new VulkanBuffer.Builder().build(null));
    }

    @Test
    void bufferBuilderRejectsInvalidDimensionsImmediately() {
        assertThrows(IllegalArgumentException.class, () -> new VulkanBuffer.Builder().setLength(0));
        assertThrows(IllegalArgumentException.class, () -> new VulkanBuffer.Builder().setSize(0));
    }

    @Test
    void imageBuilderRejectsIncompleteConfigurationBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new VulkanImage.Builder().build(null));
    }

    @Test
    void imageViewBuilderRejectsIncompleteConfigurationBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new VulkanImageView.Builder().build(null));
    }

    @Test
    void framebufferBuilderRejectsIncompleteConfigurationBeforeVulkan() {
        assertThrows(IllegalStateException.class, () -> new VulkanFramebuffer.Builder().build(null));
    }

    @Test
    void samplerBuilderRejectsInvalidEnumAndScalarValuesImmediately() {
        assertThrows(IllegalArgumentException.class, () -> new VulkanSampler.Builder().setMagFilter(-1));
        assertThrows(IllegalArgumentException.class, () -> new VulkanSampler.Builder().setMinFilter(12345));
        assertThrows(IllegalArgumentException.class, () -> new VulkanSampler.Builder().setAddressModeU(-1));
        assertThrows(IllegalArgumentException.class, () -> new VulkanSampler.Builder().setMaxAnisotropy(0.5f));
        assertThrows(IllegalArgumentException.class, () -> new VulkanSampler.Builder().setMinLod(-0.1f));
        assertThrows(IllegalArgumentException.class, () -> new VulkanSampler.Builder().setMipLodBias(Float.NaN));
    }

    @Test
    void samplerBuilderValidatesUnnormalizedCoordinateConstraintsBeforeVulkan() {
        VulkanSampler.Builder builder = new VulkanSampler.Builder()
            .setUnnormalizedCoordinates(true);

        assertThrows(IllegalStateException.class, () -> builder.build(null));
    }

    @Test
    void bufferUploadRequestRejectsEmptySourceAndMissingUsage() {
        assertThrows(IllegalArgumentException.class,
            () -> new BufferUploads.UploadRequest(ByteBuffer.allocate(0), 1));
        assertThrows(IllegalArgumentException.class,
            () -> new BufferUploads.UploadRequest(ByteBuffer.allocate(1), 0));
    }

    @Test
    void failedBuildStillConsumesBuilder() {
        VulkanBuffer.Builder builder = new VulkanBuffer.Builder();

        assertThrows(IllegalStateException.class, () -> builder.build(null));
        assertThrows(IllegalStateException.class, () -> builder.setLength(1));
        assertThrows(IllegalStateException.class, () -> builder.build(null));
    }

}
