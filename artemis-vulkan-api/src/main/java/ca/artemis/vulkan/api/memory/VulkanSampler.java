package ca.artemis.vulkan.api.memory;

import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkSamplerCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Vulkan sampler wrapper used by descriptor writes and shader sampling operations.
 */
public class VulkanSampler extends NativeResource {

    private final VulkanDevice device;
    private final long handle;

    private VulkanSampler(VulkanDevice device, long handle) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = handle;
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    /**
     * Destroys the sampler.
     * <p>
     * Closing is idempotent. The sampler must not be referenced by pending GPU work or descriptor use and must be closed before its device.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroySampler(device.getHandle(), handle, null);
    }

    /**
     * Builder for a sampler with explicit filtering, addressing, mipmapping, border color, and anisotropy settings.
     */
    public static class Builder extends SingleUseBuilder {

        private int magFilter = VK11.VK_FILTER_LINEAR;
        private int minFilter = VK11.VK_FILTER_LINEAR;
        private int addressModeU = VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT;
        private int addressModeV = VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT;
        private int addressModeW = VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT;
        private boolean anisotropyEnable = false;
        private float maxAnisotropy = 1.0f;
        private int borderColor = VK11.VK_BORDER_COLOR_INT_OPAQUE_BLACK;
        private boolean unnormalizedCoordinates = false;
        private boolean compareEnable = false;
        private int compareOp = VK11.VK_COMPARE_OP_ALWAYS;
        private int mipmapMode = VK11.VK_SAMPLER_MIPMAP_MODE_LINEAR;
        private float mipLodBias = 0.0f;
        private float minLod = 0.0f;
        private float maxLod = 1.0f;

        /**
         * Creates the sampler after validating required state.
         *
         * @param device logical device used for creation
         * @return the constructed sampler
         * @throws IllegalStateException if required builder state is missing
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public VulkanSampler build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");

            try(MemoryStack stack = MemoryStack.stackPush()) {
                VkSamplerCreateInfo samplerInfo = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(magFilter)
                    .minFilter(minFilter)
                    .addressModeU(addressModeU)
                    .addressModeV(addressModeV)
                    .addressModeW(addressModeW)
                    .anisotropyEnable(anisotropyEnable)
                    .maxAnisotropy(maxAnisotropy)
                    .borderColor(borderColor)
                    .unnormalizedCoordinates(unnormalizedCoordinates)
                    .compareEnable(compareEnable)
                    .compareOp(compareOp)
                    .mipmapMode(mipmapMode)
                    .mipLodBias(mipLodBias)
                    .minLod(minLod)
                    .maxLod(maxLod);

                LongBuffer pSampler = stack.callocLong(1);
                int result = VK11.vkCreateSampler(device.getHandle(), samplerInfo, null, pSampler);
                VulkanResult.check(result, "create sampler");

                return new VulkanSampler(device, pSampler.get(0));
            }
        }

        private static void validateFilter(int filter) {
            if(filter != VK11.VK_FILTER_NEAREST && filter != VK11.VK_FILTER_LINEAR) {
                throw new IllegalArgumentException("Sampler filter must be VK_FILTER_NEAREST or VK_FILTER_LINEAR");
            }
        }

        private static void validateAddressMode(int addressMode) {
            if(addressMode != VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT
                && addressMode != VK11.VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT
                && addressMode != VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE
                && addressMode != VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER) {
                throw new IllegalArgumentException("Unsupported sampler address mode: " + addressMode);
            }
        }

        private static boolean isValidUnnormalizedAddressMode(int addressMode) {
            return addressMode == VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE
                || addressMode == VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER;
        }

        private static void validateBorderColor(int borderColor) {
            if(borderColor != VK11.VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK
                && borderColor != VK11.VK_BORDER_COLOR_INT_TRANSPARENT_BLACK
                && borderColor != VK11.VK_BORDER_COLOR_FLOAT_OPAQUE_BLACK
                && borderColor != VK11.VK_BORDER_COLOR_INT_OPAQUE_BLACK
                && borderColor != VK11.VK_BORDER_COLOR_FLOAT_OPAQUE_WHITE
                && borderColor != VK11.VK_BORDER_COLOR_INT_OPAQUE_WHITE) {
                throw new IllegalArgumentException("Unsupported sampler border color: " + borderColor);
            }
        }

        private static void validateCompareOp(int compareOp) {
            if(compareOp < VK11.VK_COMPARE_OP_NEVER || compareOp > VK11.VK_COMPARE_OP_ALWAYS) {
                throw new IllegalArgumentException("Unsupported sampler compare operation: " + compareOp);
            }
        }

        private static void validateMipmapMode(int mipmapMode) {
            if(mipmapMode != VK11.VK_SAMPLER_MIPMAP_MODE_NEAREST && mipmapMode != VK11.VK_SAMPLER_MIPMAP_MODE_LINEAR) {
                throw new IllegalArgumentException("Sampler mipmap mode must be VK_SAMPLER_MIPMAP_MODE_NEAREST or VK_SAMPLER_MIPMAP_MODE_LINEAR");
            }
        }

        private void validate() {
            if(!Float.isFinite(maxAnisotropy) || maxAnisotropy < 1.0f) {
                throw new IllegalStateException("Sampler max anisotropy must be finite and at least 1");
            }
            if(!Float.isFinite(minLod) || !Float.isFinite(maxLod) || minLod < 0.0f || maxLod < 0.0f || minLod > maxLod) {
                throw new IllegalStateException("Sampler LOD range is invalid");
            }
            if(!Float.isFinite(mipLodBias)) {
                throw new IllegalStateException("Sampler mip LOD bias must be finite");
            }
            if(unnormalizedCoordinates) {
                if(minFilter != magFilter || mipmapMode != VK11.VK_SAMPLER_MIPMAP_MODE_NEAREST
                    || minLod != 0.0f || maxLod != 0.0f || anisotropyEnable || compareEnable
                    || !isValidUnnormalizedAddressMode(addressModeU)
                    || !isValidUnnormalizedAddressMode(addressModeV)
                    || !isValidUnnormalizedAddressMode(addressModeW)) {
                    throw new IllegalStateException("Unnormalized sampler coordinates require equal filters, nearest mipmapping, zero LOD range, clamp addressing, and no anisotropy or compare operation");
                }
            }
        }

        public Builder setMagFilter(int magFilter) {
            validateNotConsumed();
            validateFilter(magFilter);
            this.magFilter = magFilter;
            return this;
        }

        public Builder setMinFilter(int minFilter) {
            validateNotConsumed();
            validateFilter(minFilter);
            this.minFilter = minFilter;
            return this;
        }

        public Builder setAddressModeU(int addressModeU) {
            validateNotConsumed();
            validateAddressMode(addressModeU);
            this.addressModeU = addressModeU;
            return this;
        }

        public Builder setAddressModeV(int addressModeV) {
            validateNotConsumed();
            validateAddressMode(addressModeV);
            this.addressModeV = addressModeV;
            return this;
        }

        public Builder setAddressModeW(int addressModeW) {
            validateNotConsumed();
            validateAddressMode(addressModeW);
            this.addressModeW = addressModeW;
            return this;
        }

        public Builder setAnisotropyEnable(boolean anisotropyEnable) {
            validateNotConsumed();
            this.anisotropyEnable = anisotropyEnable;
            return this;
        }

        public Builder setMaxAnisotropy(float maxAnisotropy) {
            validateNotConsumed();
            if(!Float.isFinite(maxAnisotropy) || maxAnisotropy < 1.0f) {
                throw new IllegalArgumentException("Sampler max anisotropy must be finite and at least 1");
            }
            this.maxAnisotropy = maxAnisotropy;
            return this;
        }

        public Builder setBorderColor(int borderColor) {
            validateNotConsumed();
            validateBorderColor(borderColor);
            this.borderColor = borderColor;
            return this;
        }

        public Builder setUnnormalizedCoordinates(boolean unnormalizedCoordinates) {
            validateNotConsumed();
            this.unnormalizedCoordinates = unnormalizedCoordinates;
            return this;
        }

        public Builder setCompareEnable(boolean compareEnable) {
            validateNotConsumed();
            this.compareEnable = compareEnable;
            return this;
        }

        public Builder setCompareOp(int compareOp) {
            validateNotConsumed();
            validateCompareOp(compareOp);
            this.compareOp = compareOp;
            return this;
        }

        public Builder setMipmapMode(int mipmapMode) {
            validateNotConsumed();
            validateMipmapMode(mipmapMode);
            this.mipmapMode = mipmapMode;
            return this;
        }

        public Builder setMipLodBias(float mipLodBias) {
            validateNotConsumed();
            if(!Float.isFinite(mipLodBias)) {
                throw new IllegalArgumentException("Sampler mip LOD bias must be finite");
            }
            this.mipLodBias = mipLodBias;
            return this;
        }

        public Builder setMinLod(float minLod) {
            validateNotConsumed();
            if(!Float.isFinite(minLod) || minLod < 0.0f) {
                throw new IllegalArgumentException("Sampler min LOD must be finite and non-negative");
            }
            this.minLod = minLod;
            return this;
        }

        public Builder setMaxLod(float maxLod) {
            validateNotConsumed();
            if(!Float.isFinite(maxLod) || maxLod < 0.0f) {
                throw new IllegalArgumentException("Sampler max LOD must be finite and non-negative");
            }
            this.maxLod = maxLod;
            return this;
        }
    }
}
