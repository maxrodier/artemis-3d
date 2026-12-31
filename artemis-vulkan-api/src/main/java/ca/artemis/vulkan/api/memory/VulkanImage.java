package ca.artemis.vulkan.api.memory;

import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.util.vma.VmaAllocationCreateInfo;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkExtent3D;
import org.lwjgl.vulkan.VkImageCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Vulkan image and its VMA allocation.
 * <p>
 * The image does not track its current layout. Layout transitions remain the responsibility of command-recording
 * code, as Vulkan requires explicit synchronization and layout knowledge at usage sites.
 */
public class VulkanImage extends NativeResource {

    private final VulkanMemoryAllocator allocator;
    private final long handle;
    private final long allocationHandle;
    private final int width;
    private final int height;
    private final int mipLevels;

    private VulkanImage(VulkanMemoryAllocator allocator, long handle, long allocationHandle, int width, int height, int mipLevels) {
        this.allocator = Objects.requireNonNull(allocator, "allocator");
        this.handle = handle;
        this.allocationHandle = allocationHandle;
        this.width = width;
        this.height = height;
        this.mipLevels = mipLevels;
    }

    /**
     * Destroys the image and its allocation.
     * <p>
     * Closing is idempotent. The image must not be used by pending GPU work and must be closed before its allocator.
     */
    @Override
    protected void closeResource() {
        Vma.vmaDestroyImage(allocator.getHandle(), handle, allocationHandle);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    public long getAllocationHandle() {
        requireOpen();
        return allocationHandle;
    }

    public int getWidth() {
        requireOpen();
        return width;
    }

    public int getHeight() {
        requireOpen();
        return height;
    }

    public int getMipLevels() {
        requireOpen();
        return mipLevels;
    }

    /**
     * Builder for a Vulkan image backed by one VMA allocation.
     */
    public static class Builder extends SingleUseBuilder {

        private int imageType = VK11.VK_IMAGE_TYPE_2D;
        private int extentWidth;
        private int extentHeight;
        private int extentDepth = 1;
        private int mipLevels = 1;
        private int arrayLayers = 1;
        private int format;
        private boolean formatSet;
        private int tiling = VK11.VK_IMAGE_TILING_OPTIMAL;
        private int initialLayout = VK11.VK_IMAGE_LAYOUT_UNDEFINED;
        private int usage;
        private boolean usageSet;
        private int sharingMode = VK11.VK_SHARING_MODE_EXCLUSIVE;
        private int samples = VK11.VK_SAMPLE_COUNT_1_BIT;
        private MemoryIntent memoryIntent;

        /**
         * Creates the image after validating dimensions, format, usage, mip levels, layers, and sample count.
         *
         * @param allocator VMA allocator used for creation
         * @return the constructed image wrapper
         * @throws IllegalStateException if required builder state is missing or invalid
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public VulkanImage build(VulkanMemoryAllocator allocator) {
            consume();
            validate();
            Objects.requireNonNull(allocator, "allocator");

            try(MemoryStack stack = MemoryStack.stackPush()) {
                VkImageCreateInfo pImageCreateInfo = VkImageCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(imageType)
                    .extent(VkExtent3D.calloc(stack).set(extentWidth, extentHeight, extentDepth))
                    .mipLevels(mipLevels)
                    .arrayLayers(arrayLayers)
                    .format(format)
                    .tiling(tiling)
                    .initialLayout(initialLayout)
                    .usage(usage)
                    .sharingMode(sharingMode)
                    .samples(samples);

                VmaAllocationCreateInfo pAllocationCreateInfo = VmaAllocationCreateInfo.calloc(stack)
                    .usage(memoryIntent.getVmaUsage())
                    .flags(memoryIntent.getVmaAllocationFlags());

                LongBuffer pImage = stack.callocLong(1);
                PointerBuffer pAllocation = stack.callocPointer(1);
                int result = Vma.vmaCreateImage(allocator.getHandle(), pImageCreateInfo, pAllocationCreateInfo, pImage, pAllocation, null);
                VulkanResult.check(result, "create Vulkan image");

                return new VulkanImage(allocator, pImage.get(0), pAllocation.get(0), extentWidth, extentHeight, mipLevels);
            }
        }

        private void validate() {
            if(extentWidth <= 0 || extentHeight <= 0 || extentDepth <= 0) {
                throw new IllegalStateException("Image extent dimensions must be positive");
            }
            if(mipLevels <= 0) {
                throw new IllegalStateException("Image mip level count must be positive");
            }
            if(arrayLayers <= 0) {
                throw new IllegalStateException("Image array layer count must be positive");
            }
            if(!formatSet || format == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalStateException("Image format must be set");
            }
            if(!usageSet || usage == 0) {
                throw new IllegalStateException("Image usage must be set");
            }
            if(samples <= 0 || Integer.bitCount(samples) != 1) {
                throw new IllegalStateException("Image sample count must be a single Vulkan sample-count bit");
            }
            if(memoryIntent == null) {
                throw new IllegalStateException("Image memory intent must be set");
            }
        }

        public Builder setImageType(int imageType) {
            validateNotConsumed();
            this.imageType = imageType;
            return this;
        }

        public Builder setExtentWidth(int width) {
            validateNotConsumed();
            if(width <= 0) {
                throw new IllegalArgumentException("Image width must be positive");
            }
            this.extentWidth = width;
            return this;
        }

        public Builder setExtentHeight(int height) {
            validateNotConsumed();
            if(height <= 0) {
                throw new IllegalArgumentException("Image height must be positive");
            }
            this.extentHeight = height;
            return this;
        }

        public Builder setExtentDepth(int depth) {
            validateNotConsumed();
            if(depth <= 0) {
                throw new IllegalArgumentException("Image depth must be positive");
            }
            this.extentDepth = depth;
            return this;
        }

        public Builder setMipLevels(int mipLevels) {
            validateNotConsumed();
            if(mipLevels <= 0) {
                throw new IllegalArgumentException("Image mip level count must be positive");
            }
            this.mipLevels = mipLevels;
            return this;
        }

        public Builder setArrayLayers(int arrayLayers) {
            validateNotConsumed();
            if(arrayLayers <= 0) {
                throw new IllegalArgumentException("Image array layer count must be positive");
            }
            this.arrayLayers = arrayLayers;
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

        public Builder setTiling(int tiling) {
            validateNotConsumed();
            this.tiling = tiling;
            return this;
        }

        public Builder setInitialLayout(int initialLayout) {
            validateNotConsumed();
            this.initialLayout = initialLayout;
            return this;
        }

        public Builder setUsage(int usage) {
            validateNotConsumed();
            if(usage == 0) {
                throw new IllegalArgumentException("Image usage must not be zero");
            }
            this.usage = usage;
            this.usageSet = true;
            return this;
        }

        /**
         * Sets the high-level allocation intent.
         *
         * @param memoryIntent intended host/device memory behavior
         * @return this builder
         */
        public Builder setMemoryIntent(MemoryIntent memoryIntent) {
            validateNotConsumed();
            this.memoryIntent = Objects.requireNonNull(memoryIntent, "memoryIntent");
            return this;
        }

        public Builder setSharingMode(int sharingMode) {
            validateNotConsumed();
            this.sharingMode = sharingMode;
            return this;
        }

        public Builder setSamples(int samples) {
            validateNotConsumed();
            if(samples <= 0) {
                throw new IllegalArgumentException("Image sample count must be positive");
            }
            this.samples = samples;
            return this;
        }
    }
}
