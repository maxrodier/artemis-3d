package ca.artemis.vulkan.api.framebuffer;

import java.util.Objects;

import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Collection of per-frame color/depth images, image views, and framebuffers.
 * <p>
 * The object owns the resources stored in its arrays. They must not be closed independently; {@link #close()}
 * destroys framebuffers first, then image views, then allocated images.
 */
public class FramebufferObject extends NativeResource {

    protected final VulkanImage[] images;
    protected final VulkanImageView[] imageViews;
    protected final VulkanFramebuffer[] framebuffers;

    protected FramebufferObject(VulkanImage[] images, VulkanImageView[] imageViews, VulkanFramebuffer[] framebuffers) {
        this.images = images.clone();
        this.imageViews = imageViews.clone();
        this.framebuffers = framebuffers.clone();
    }

    /**
     * Destroys all owned framebuffers, image views, and images in dependency order.
     * <p>
     * Closing is idempotent. The contained resources must not be used by pending GPU work.
     */
    @Override
    protected void closeResource() {
        for(VulkanFramebuffer framebuffer : framebuffers) {
            framebuffer.close();
        }

        for(VulkanImageView imageView : imageViews) {
            imageView.close();
        }

        for(VulkanImage image : images) {
            image.close();
        }
    }

    public int getImageCount() {
        requireOpen();
        return images.length;
    }

    public VulkanImage getImage(int index) {
        requireOpen();
        return images[index];
    }

    public int getImageViewCount() {
        requireOpen();
        return imageViews.length;
    }

    public VulkanImageView getImageView(int index) {
        requireOpen();
        return imageViews[index];
    }

    public int getFramebufferCount() {
        requireOpen();
        return framebuffers.length;
    }

    public VulkanFramebuffer getFramebuffer(int index) {
        requireOpen();
        return framebuffers[index];
    }

    /**
     * Builder for a complete framebuffer object and its dependent resources.
     * <p>
     * If construction fails part-way through, resources already created by the builder are destroyed before the
     * failure is rethrown.
     */
    public static class Builder extends SingleUseBuilder {

        //TODO: Support more attachments types
        /*
        public static enum Attachment {
            COLOR,
            DEPTH;
        }
        private final Set<Attachment> attachments = new HashSet<>();
        */

        private RenderPass renderPass;
        private int width;
        private int height;
        private int format;
        private boolean formatSet;
        private int frameCount = 2;
        private int imageUsage;
        private boolean imageUsageSet;

        /**
         * Creates the configured images, image views, and framebuffers.
         *
         * @param device logical device used for object creation
         * @param memoryAllocator allocator used for the color and optional depth images
         * @return a fully constructed framebuffer object
         * @throws IllegalStateException if required builder state is missing or inconsistent
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public FramebufferObject build(VulkanDevice device, VulkanMemoryAllocator memoryAllocator) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");
            Objects.requireNonNull(memoryAllocator, "memoryAllocator");

            VulkanImage[] images = null;
            VulkanImageView[] imageViews = null;
            VulkanFramebuffer[] framebuffers = null;
            try {
                images = createImages(memoryAllocator);
                imageViews = createImageViews(device, images);
                framebuffers = createFramebuffers(device, imageViews);

                return new FramebufferObject(images, imageViews, framebuffers);
            } catch(RuntimeException | Error e) {
                if(framebuffers != null) {
                    closeFramebuffers(framebuffers);
                }
                if(imageViews != null) {
                    closeImageViews(imageViews);
                }
                if(images != null) {
                    closeImages(images);
                }
                throw e;
            }
        }

        private void validate() {
            if(renderPass == null) {
                throw new IllegalStateException("Framebuffer object render pass must be set");
            }
            if(width <= 0 || height <= 0) {
                throw new IllegalStateException("Framebuffer object width and height must be positive");
            }
            if(!formatSet || format == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalStateException("Framebuffer object format must be set");
            }
            if(frameCount <= 0) {
                throw new IllegalStateException("Framebuffer object frame count must be positive");
            }
            if(!imageUsageSet || imageUsage == 0) {
                throw new IllegalStateException("Framebuffer object image usage must be set");
            }
        }

        public Builder setRenderPass(RenderPass renderPass) {
            validateNotConsumed();
            this.renderPass = Objects.requireNonNull(renderPass, "renderPass");
            return this;
        }

        public Builder setWidth(int width) {
            validateNotConsumed();
            if(width <= 0) {
                throw new IllegalArgumentException("Framebuffer object width must be positive");
            }
            this.width = width;
            return this;
        }

        public Builder setHeight(int height) {
            validateNotConsumed();
            if(height <= 0) {
                throw new IllegalArgumentException("Framebuffer object height must be positive");
            }
            this.height = height;
            return this;
        }

        public Builder setFormat(int format) {
            validateNotConsumed();
            if(format == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalArgumentException("Framebuffer object format must not be VK_FORMAT_UNDEFINED");
            }
            this.format = format;
            this.formatSet = true;
            return this;
        }

        public Builder setFrameCount(int frameCount) {
            validateNotConsumed();
            if(frameCount <= 0) {
                throw new IllegalArgumentException("Framebuffer object frame count must be positive");
            }
            this.frameCount = frameCount;
            return this;
        }


        /**
         * Sets the exact Vulkan image usage requested for the framebuffer images.
         *
         * @param imageUsage Vulkan image-usage bitmask
         * @return this builder
         */
        public Builder setImageUsage(int imageUsage) {
            validateNotConsumed();
            if(imageUsage == 0) {
                throw new IllegalArgumentException("Framebuffer object image usage must not be zero");
            }
            this.imageUsage = imageUsage;
            this.imageUsageSet = true;
            return this;
        }

        private VulkanImage[] createImages(VulkanMemoryAllocator memoryAllocator) {
            VulkanImage[] images = new VulkanImage[frameCount];
            int createdCount = 0;
            try {
                for(int i = 0; i < images.length; i++) {
                    images[i] = new VulkanImage.Builder()
                        .setExtentWidth(width)
                        .setExtentHeight(height)
                        .setFormat(format)
                        .setUsage(imageUsage)
                        .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                        .build(memoryAllocator);
                    createdCount++;
                }
                return images;
            } catch(RuntimeException | Error e) {
                for(int i = 0; i < createdCount; i++) {
                    images[i].close();
                }
                throw e;
            }
        }

        private VulkanImageView[] createImageViews(VulkanDevice device, VulkanImage[] images) {
            VulkanImageView[] imageViews = new VulkanImageView[frameCount];
            int createdCount = 0;
            try {
                for(int i = 0; i < imageViews.length; i++) {
                    imageViews[i] = new VulkanImageView.Builder()
                        .setImage(images[i].getHandle())
                        .setFormat(format)
                        .setComponentR(VK11.VK_COMPONENT_SWIZZLE_R)
                        .setComponentG(VK11.VK_COMPONENT_SWIZZLE_G)
                        .setComponentB(VK11.VK_COMPONENT_SWIZZLE_B)
                        .setComponentA(VK11.VK_COMPONENT_SWIZZLE_A)
                        .build(device);
                    createdCount++;
                }
                return imageViews;
            } catch(RuntimeException | Error e) {
                for(int i = 0; i < createdCount; i++) {
                    imageViews[i].close();
                }
                throw e;
            }
        }

        private VulkanFramebuffer[] createFramebuffers(VulkanDevice device, VulkanImageView[] imageViews) {
            VulkanFramebuffer[] framebuffers = new VulkanFramebuffer[frameCount];
            int createdCount = 0;
            try {
                for(int i = 0; i < framebuffers.length; i++) {
                    framebuffers[i] = new VulkanFramebuffer.Builder()
                        .addAttachment(imageViews[i])
                        .setRenderPass(renderPass.getHandle())
                        .setWidth(width)
                        .setHeight(height)
                        .setLayers(1)
                        .build(device);
                    createdCount++;
                }
                return framebuffers;
            } catch(RuntimeException | Error e) {
                for(int i = 0; i < createdCount; i++) {
                    framebuffers[i].close();
                }
                throw e;
            }
        }

        private static void closeFramebuffers(VulkanFramebuffer[] framebuffers) {
            for(VulkanFramebuffer framebuffer : framebuffers) {
                if(framebuffer != null) {
                    framebuffer.close();
                }
            }
        }

        private static void closeImageViews(VulkanImageView[] imageViews) {
            for(VulkanImageView imageView : imageViews) {
                if(imageView != null) {
                    imageView.close();
                }
            }
        }

        private static void closeImages(VulkanImage[] images) {
            for(VulkanImage image : images) {
                if(image != null) {
                    image.close();
                }
            }
        }
    }
}
