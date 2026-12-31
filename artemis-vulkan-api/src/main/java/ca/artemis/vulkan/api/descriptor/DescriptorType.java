package ca.artemis.vulkan.api.descriptor;

import org.lwjgl.vulkan.VK11;

/**
 * Type-safe core Vulkan descriptor type.
 * <p>
 * The enum also models which payload shape Vulkan expects for the type. This lets descriptor writes reject mismatched
 * buffer/image/sampler data before calling {@code vkUpdateDescriptorSets}.
 */
public enum DescriptorType {

    SAMPLER(VK11.VK_DESCRIPTOR_TYPE_SAMPLER, PayloadKind.SAMPLER),
    COMBINED_IMAGE_SAMPLER(VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, PayloadKind.IMAGE_SAMPLER),
    SAMPLED_IMAGE(VK11.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE, PayloadKind.IMAGE),
    STORAGE_IMAGE(VK11.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, PayloadKind.IMAGE),
    UNIFORM_TEXEL_BUFFER(VK11.VK_DESCRIPTOR_TYPE_UNIFORM_TEXEL_BUFFER, PayloadKind.TEXEL_BUFFER),
    STORAGE_TEXEL_BUFFER(VK11.VK_DESCRIPTOR_TYPE_STORAGE_TEXEL_BUFFER, PayloadKind.TEXEL_BUFFER),
    UNIFORM_BUFFER(VK11.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER, PayloadKind.BUFFER),
    STORAGE_BUFFER(VK11.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, PayloadKind.BUFFER),
    UNIFORM_BUFFER_DYNAMIC(VK11.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC, PayloadKind.BUFFER),
    STORAGE_BUFFER_DYNAMIC(VK11.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER_DYNAMIC, PayloadKind.BUFFER),
    INPUT_ATTACHMENT(VK11.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT, PayloadKind.IMAGE);

    private final int vulkanType;
    private final PayloadKind payloadKind;

    DescriptorType(int vulkanType, PayloadKind payloadKind) {
        this.vulkanType = vulkanType;
        this.payloadKind = payloadKind;
    }

    int getVulkanType() {
        return vulkanType;
    }

    /**
     * Returns whether this type is written with {@code VkDescriptorBufferInfo}.
     *
     * @return true for buffer descriptor types
     */
    public boolean usesBufferInfo() {
        return payloadKind == PayloadKind.BUFFER;
    }

    /**
     * Returns whether this type is written with {@code VkDescriptorImageInfo}.
     *
     * @return true for sampler and image descriptor types
     */
    public boolean usesImageInfo() {
        return payloadKind == PayloadKind.SAMPLER
            || payloadKind == PayloadKind.IMAGE_SAMPLER
            || payloadKind == PayloadKind.IMAGE;
    }

    /**
     * Returns whether the current descriptor-write API supports this type.
     * <p>
     * Texel buffers require buffer-view objects and are not yet modeled by the API.
     *
     * @return true when writes are supported
     */
    public boolean isWriteSupported() {
        return payloadKind != PayloadKind.TEXEL_BUFFER;
    }

    public boolean requiresImageView() {
        return payloadKind == PayloadKind.IMAGE_SAMPLER || payloadKind == PayloadKind.IMAGE;
    }

    public boolean requiresSampler() {
        return payloadKind == PayloadKind.SAMPLER || payloadKind == PayloadKind.IMAGE_SAMPLER;
    }

    public boolean permitsImageView() {
        return requiresImageView();
    }

    public boolean permitsSampler() {
        return requiresSampler();
    }

    enum PayloadKind {
        SAMPLER,
        IMAGE_SAMPLER,
        IMAGE,
        TEXEL_BUFFER,
        BUFFER
    }
}
