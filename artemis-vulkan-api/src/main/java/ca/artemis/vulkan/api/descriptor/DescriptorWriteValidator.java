package ca.artemis.vulkan.api.descriptor;

import java.util.Objects;

/**
 * GPU-independent validation of descriptor payload shapes against descriptor types.
 */
final class DescriptorWriteValidator {

    private DescriptorWriteValidator() {
    }

    enum WritePayload {
        BUFFER,
        IMAGE
    }

    static void validatePayloadType(DescriptorType descriptorType, WritePayload payload) {
        Objects.requireNonNull(descriptorType, "descriptorType");
        Objects.requireNonNull(payload, "payload");
        if(!descriptorType.isWriteSupported()) {
            throw new IllegalArgumentException("Descriptor type " + descriptorType
                + " requires texel buffer views, which are not yet supported by descriptor writes");
        }
        if(payload == WritePayload.BUFFER && !descriptorType.usesBufferInfo()) {
            throw new IllegalArgumentException("Descriptor type " + descriptorType + " does not accept buffer descriptor data");
        }
        if(payload == WritePayload.IMAGE && !descriptorType.usesImageInfo()) {
            throw new IllegalArgumentException("Descriptor type " + descriptorType + " does not accept image descriptor data");
        }
    }

    static void validateImageComponents(DescriptorType descriptorType, boolean hasImageView, boolean hasSampler, int imageLayout) {
        Objects.requireNonNull(descriptorType, "descriptorType");
        if(descriptorType.requiresImageView() && !hasImageView) {
            throw new IllegalArgumentException("Descriptor type " + descriptorType + " requires an image view");
        }
        if(!descriptorType.permitsImageView() && hasImageView) {
            throw new IllegalArgumentException("Descriptor type " + descriptorType + " must not contain an image view");
        }
        if(descriptorType.requiresSampler() && !hasSampler) {
            throw new IllegalArgumentException("Descriptor type " + descriptorType + " requires a sampler");
        }
        if(!descriptorType.permitsSampler() && hasSampler) {
            throw new IllegalArgumentException("Descriptor type " + descriptorType + " must not contain a sampler");
        }
    }
}
