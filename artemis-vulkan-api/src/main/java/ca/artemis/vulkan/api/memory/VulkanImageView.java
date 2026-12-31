package ca.artemis.vulkan.api.memory;

import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkImageViewCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Vulkan image-view wrapper.
 * <p>
 * The view does not own the image it references. The referenced image must outlive this object.
 */
public class VulkanImageView extends NativeResource {

    private final VulkanDevice device;
    private final long handle;

    private VulkanImageView(VulkanDevice device, long handle) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = handle;
    }

    /**
     * Destroys the image view.
     * <p>
     * Closing is idempotent. The view must not be referenced by pending GPU work and must be closed before its device.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyImageView(device.getHandle(), handle, null);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    /**
     * Builder for a two-dimensional image view with explicit format, aspect mask, and component mapping.
     */
    public static class Builder extends SingleUseBuilder {

        private long image;
        private int viewType = VK11.VK_IMAGE_VIEW_TYPE_2D;
        private int format;
        private boolean formatSet;
        private int componentR = VK11.VK_COMPONENT_SWIZZLE_IDENTITY;
        private int componentG = VK11.VK_COMPONENT_SWIZZLE_IDENTITY;
        private int componentB = VK11.VK_COMPONENT_SWIZZLE_IDENTITY;
        private int componentA = VK11.VK_COMPONENT_SWIZZLE_IDENTITY;
        private int aspectMask = VK11.VK_IMAGE_ASPECT_COLOR_BIT;
        private int baseMipLevel = 0;
        private int levelCount = 1;
        private int baseArrayLayer = 0;
        private int layerCount = 1;

        /**
         * Creates the image view after validating image, format, aspect mask, mip levels, layers, and swizzles.
         *
         * @param device logical device used for creation
         * @return the constructed image view
         * @throws IllegalStateException if required builder state is missing
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public VulkanImageView build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");

            try(MemoryStack stack = MemoryStack.stackPush()) {
                VkImageViewCreateInfo pImageViewCreateInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image)
                    .viewType(viewType)
                    .format(format)
                    .components(it -> it
                        .r(componentR)
                        .g(componentG)
                        .b(componentB)
                        .a(componentA))
                    .subresourceRange(it -> it
                        .aspectMask(aspectMask)
                        .baseMipLevel(baseMipLevel)
                        .levelCount(levelCount)
                        .baseArrayLayer(baseArrayLayer)
                        .layerCount(layerCount));

                LongBuffer pImageView = stack.callocLong(1);
                int result = VK11.vkCreateImageView(device.getHandle(), pImageViewCreateInfo, null, pImageView);
                VulkanResult.check(result, "create image view");
                return new VulkanImageView(device, pImageView.get(0));
            }
        }

        private void validate() {
            if(image == VK11.VK_NULL_HANDLE) {
                throw new IllegalStateException("Image view image must be set");
            }
            if(!formatSet || format == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalStateException("Image view format must be set");
            }
            if(aspectMask == 0) {
                throw new IllegalStateException("Image view aspect mask must not be zero");
            }
            if(baseMipLevel < 0 || baseArrayLayer < 0) {
                throw new IllegalStateException("Image view base mip level and array layer must not be negative");
            }
            if(levelCount <= 0 || layerCount <= 0) {
                throw new IllegalStateException("Image view mip level and array layer counts must be positive");
            }
        }

        public Builder setImage(long image) {
            validateNotConsumed();
            if(image == VK11.VK_NULL_HANDLE) {
                throw new IllegalArgumentException("Image must not be VK_NULL_HANDLE");
            }
            this.image = image;
            return this;
        }

        public Builder setViewType(int viewType) {
            validateNotConsumed();
            this.viewType = viewType;
            return this;
        }

        public Builder setFormat(int format) {
            validateNotConsumed();
            if(format == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalArgumentException("Format must not be VK_FORMAT_UNDEFINED");
            }
            this.format = format;
            this.formatSet = true;
            return this;
        }

        public Builder setComponentR(int componentR) {
            validateNotConsumed();
            this.componentR = componentR;
            return this;
        }

        public Builder setComponentG(int componentG) {
            validateNotConsumed();
            this.componentG = componentG;
            return this;
        }

        public Builder setComponentB(int componentB) {
            validateNotConsumed();
            this.componentB = componentB;
            return this;
        }

        public Builder setComponentA(int componentA) {
            validateNotConsumed();
            this.componentA = componentA;
            return this;
        }

        public Builder setAspectMask(int aspectMask) {
            validateNotConsumed();
            if(aspectMask == 0) {
                throw new IllegalArgumentException("Aspect mask must not be zero");
            }
            this.aspectMask = aspectMask;
            return this;
        }

        public Builder setBaseMipLevel(int baseMipLevel) {
            validateNotConsumed();
            if(baseMipLevel < 0) {
                throw new IllegalArgumentException("Base mip level must not be negative");
            }
            this.baseMipLevel = baseMipLevel;
            return this;
        }

        public Builder setLevelCount(int levelCount) {
            validateNotConsumed();
            if(levelCount <= 0) {
                throw new IllegalArgumentException("Mip level count must be positive");
            }
            this.levelCount = levelCount;
            return this;
        }

        public Builder setBaseArrayLayer(int baseArrayLayer) {
            validateNotConsumed();
            if(baseArrayLayer < 0) {
                throw new IllegalArgumentException("Base array layer must not be negative");
            }
            this.baseArrayLayer = baseArrayLayer;
            return this;
        }

        public Builder setLayerCount(int layerCount) {
            validateNotConsumed();
            if(layerCount <= 0) {
                throw new IllegalArgumentException("Array layer count must be positive");
            }
            this.layerCount = layerCount;
            return this;
        }
    }
}
