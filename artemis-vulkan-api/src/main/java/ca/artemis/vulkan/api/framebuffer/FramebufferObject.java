package ca.artemis.vulkan.api.framebuffer;

import java.util.ArrayList;
import java.util.List;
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
 * Attachment order is the primary color attachment first, followed by configured extra color attachments, followed
 * by the optional depth attachment. The object owns the resources stored in its arrays. They must not be closed
 * independently; {@link #close()} destroys framebuffers first, then image views, then allocated images.
 */
public class FramebufferObject extends NativeResource {

    protected final VulkanImage[] images;
    protected final VulkanImageView[] imageViews;
    protected final VulkanFramebuffer[] framebuffers;
    protected final VulkanImage[] depthImages;
    protected final VulkanImageView[] depthImageViews;
    protected final VulkanImage[][] extraImages;
    protected final VulkanImageView[][] extraImageViews;

    protected FramebufferObject(VulkanImage[] images, VulkanImageView[] imageViews, VulkanFramebuffer[] framebuffers,
                                VulkanImage[] depthImages, VulkanImageView[] depthImageViews,
                                VulkanImage[][] extraImages, VulkanImageView[][] extraImageViews) {
        this.images = images.clone();
        this.imageViews = imageViews.clone();
        this.framebuffers = framebuffers.clone();
        this.depthImages = depthImages == null ? new VulkanImage[0] : depthImages.clone();
        this.depthImageViews = depthImageViews == null ? new VulkanImageView[0] : depthImageViews.clone();
        this.extraImages = copyMatrix(extraImages);
        this.extraImageViews = copyMatrix(extraImageViews);
    }

    private static VulkanImage[][] copyMatrix(VulkanImage[][] matrix) {
        if(matrix == null) {
            return new VulkanImage[0][];
        }
        VulkanImage[][] copy = new VulkanImage[matrix.length][];
        for(int i = 0; i < matrix.length; i++) {
            copy[i] = matrix[i].clone();
        }
        return copy;
    }

    private static VulkanImageView[][] copyMatrix(VulkanImageView[][] matrix) {
        if(matrix == null) {
            return new VulkanImageView[0][];
        }
        VulkanImageView[][] copy = new VulkanImageView[matrix.length][];
        for(int i = 0; i < matrix.length; i++) {
            copy[i] = matrix[i].clone();
        }
        return copy;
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
        for(VulkanImageView[] row : extraImageViews) {
            for(VulkanImageView imageView : row) {
                imageView.close();
            }
        }
        for(VulkanImageView imageView : depthImageViews) {
            imageView.close();
        }

        for(VulkanImage image : images) {
            image.close();
        }
        for(VulkanImage[] row : extraImages) {
            for(VulkanImage image : row) {
                image.close();
            }
        }
        for(VulkanImage image : depthImages) {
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

    public boolean hasDepthAttachment() {
        requireOpen();
        return depthImageViews.length != 0;
    }

    public VulkanImageView getDepthImageView(int index) {
        requireOpen();
        if(depthImageViews.length == 0) {
            throw new IllegalStateException("Framebuffer object has no depth attachment");
        }
        return depthImageViews[index];
    }

    public int getExtraColorAttachmentCount() {
        requireOpen();
        return extraImageViews.length;
    }

    public VulkanImageView getExtraImageView(int attachment, int frame) {
        requireOpen();
        return extraImageViews[attachment][frame];
    }

    /**
     * Builder for a complete framebuffer object and its dependent resources.
     * <p>
     * If construction fails part-way through, resources already created by the builder are destroyed before the
     * failure is rethrown.
     */
    public static class Builder extends SingleUseBuilder {

        private RenderPass renderPass;
        private int width;
        private int height;
        private int format;
        private boolean formatSet;
        private int depthFormat;
        private boolean depthFormatSet;
        private final List<Integer> extraColorFormats = new ArrayList<>();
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
            VulkanImage[] depthImages = null;
            VulkanImageView[] depthImageViews = null;
            VulkanImage[][] extraImages = null;
            VulkanImageView[][] extraImageViews = null;
            VulkanFramebuffer[] framebuffers = null;
            try {
                images = createImages(memoryAllocator);
                imageViews = createImageViews(device, images);
                depthImages = depthFormatSet ? createDepthImages(memoryAllocator) : null;
                depthImageViews = depthImages == null ? null : createDepthImageViews(device, depthImages);
                extraImages = createExtraImages(memoryAllocator);
                extraImageViews = createExtraImageViews(device, extraImages);
                framebuffers = createFramebuffers(device, imageViews, depthImageViews, extraImageViews);

                return new FramebufferObject(images, imageViews, framebuffers, depthImages, depthImageViews, extraImages, extraImageViews);
            } catch(RuntimeException | Error e) {
                if(framebuffers != null) {
                    closeFramebuffers(framebuffers);
                }
                if(imageViews != null) {
                    closeImageViews(imageViews);
                }
                closeImageViewMatrix(extraImageViews);
                if(depthImageViews != null) {
                    closeImageViews(depthImageViews);
                }
                if(images != null) {
                    closeImages(images);
                }
                closeImageMatrix(extraImages);
                if(depthImages != null) {
                    closeImages(depthImages);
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
            for(Integer extraFormat : extraColorFormats) {
                if(extraFormat == VK11.VK_FORMAT_UNDEFINED) {
                    throw new IllegalStateException("Framebuffer object extra color attachment format must not be VK_FORMAT_UNDEFINED");
                }
            }
            if(depthFormatSet && depthFormat == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalStateException("Framebuffer object depth format must not be VK_FORMAT_UNDEFINED");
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

        /**
         * Enables a per-frame depth attachment with the supplied depth format.
         *
         * @param depthFormat Vulkan depth format
         * @return this builder
         */
        public Builder setDepthFormat(int depthFormat) {
            validateNotConsumed();
            if(depthFormat == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalArgumentException("Framebuffer object depth format must not be VK_FORMAT_UNDEFINED");
            }
            this.depthFormat = depthFormat;
            this.depthFormatSet = true;
            return this;
        }

        /**
         * Adds one extra per-frame color attachment. Extra attachments are ordered after the primary color attachment
         * and before the optional depth attachment, matching {@link RenderPass.Builder} attachment ordering.
         *
         * @param format Vulkan color format
         * @return this builder
         */
        public Builder addExtraColorAttachment(int format) {
            validateNotConsumed();
            if(format == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalArgumentException("Framebuffer object extra color attachment format must not be VK_FORMAT_UNDEFINED");
            }
            extraColorFormats.add(format);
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
         * Sets the exact Vulkan image usage requested for the primary framebuffer images.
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

        private VulkanImage[] createDepthImages(VulkanMemoryAllocator memoryAllocator) {
            VulkanImage[] images = new VulkanImage[frameCount];
            int createdCount = 0;
            try {
                for(int i = 0; i < images.length; i++) {
                    images[i] = new VulkanImage.Builder()
                        .setExtentWidth(width)
                        .setExtentHeight(height)
                        .setFormat(depthFormat)
                        .setUsage(VK11.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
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

        private VulkanImageView[] createDepthImageViews(VulkanDevice device, VulkanImage[] images) {
            VulkanImageView[] imageViews = new VulkanImageView[frameCount];
            int createdCount = 0;
            try {
                for(int i = 0; i < imageViews.length; i++) {
                    imageViews[i] = new VulkanImageView.Builder()
                        .setImage(images[i].getHandle())
                        .setFormat(depthFormat)
                        .setAspectMask(VK11.VK_IMAGE_ASPECT_DEPTH_BIT)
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

        private VulkanImage[][] createExtraImages(VulkanMemoryAllocator memoryAllocator) {
            VulkanImage[][] images = new VulkanImage[extraColorFormats.size()][frameCount];
            int createdAttachments = 0;
            int createdFrames = 0;
            try {
                for(int attachment = 0; attachment < images.length; attachment++) {
                    createdFrames = 0;
                    for(int frame = 0; frame < frameCount; frame++) {
                        images[attachment][frame] = new VulkanImage.Builder()
                            .setExtentWidth(width)
                            .setExtentHeight(height)
                            .setFormat(extraColorFormats.get(attachment))
                            .setUsage(VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT
                                | VK11.VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT
                                | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
                            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                            .build(memoryAllocator);
                        createdFrames++;
                    }
                    createdAttachments++;
                }
                return images;
            } catch(RuntimeException | Error e) {
                for(int attachment = 0; attachment <= createdAttachments && attachment < images.length; attachment++) {
                    int count = attachment == createdAttachments ? createdFrames : frameCount;
                    for(int frame = 0; frame < count; frame++) {
                        if(images[attachment][frame] != null) {
                            images[attachment][frame].close();
                        }
                    }
                }
                throw e;
            }
        }

        private VulkanImageView[][] createExtraImageViews(VulkanDevice device, VulkanImage[][] images) {
            VulkanImageView[][] imageViews = new VulkanImageView[extraColorFormats.size()][frameCount];
            int createdAttachments = 0;
            int createdFrames = 0;
            try {
                for(int attachment = 0; attachment < imageViews.length; attachment++) {
                    createdFrames = 0;
                    for(int frame = 0; frame < frameCount; frame++) {
                        imageViews[attachment][frame] = new VulkanImageView.Builder()
                            .setImage(images[attachment][frame].getHandle())
                            .setFormat(extraColorFormats.get(attachment))
                            .build(device);
                        createdFrames++;
                    }
                    createdAttachments++;
                }
                return imageViews;
            } catch(RuntimeException | Error e) {
                for(int attachment = 0; attachment <= createdAttachments && attachment < imageViews.length; attachment++) {
                    int count = attachment == createdAttachments ? createdFrames : frameCount;
                    for(int frame = 0; frame < count; frame++) {
                        if(imageViews[attachment][frame] != null) {
                            imageViews[attachment][frame].close();
                        }
                    }
                }
                throw e;
            }
        }

        private VulkanFramebuffer[] createFramebuffers(VulkanDevice device, VulkanImageView[] imageViews,
                                                       VulkanImageView[] depthImageViews, VulkanImageView[][] extraImageViews) {
            VulkanFramebuffer[] framebuffers = new VulkanFramebuffer[frameCount];
            int createdCount = 0;
            try {
                for(int i = 0; i < framebuffers.length; i++) {
                    VulkanFramebuffer.Builder framebuffer = new VulkanFramebuffer.Builder()
                        .addAttachment(imageViews[i])
                        .setRenderPass(renderPass.getHandle())
                        .setWidth(width)
                        .setHeight(height)
                        .setLayers(1);
                    for(VulkanImageView[] row : extraImageViews) {
                        framebuffer.addAttachment(row[i]);
                    }
                    if(depthImageViews != null) {
                        framebuffer.addAttachment(depthImageViews[i]);
                    }
                    framebuffers[i] = framebuffer.build(device);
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

        private static void closeImageViewMatrix(VulkanImageView[][] imageViews) {
            if(imageViews == null) {
                return;
            }
            for(VulkanImageView[] row : imageViews) {
                if(row != null) {
                    closeImageViews(row);
                }
            }
        }

        private static void closeImageMatrix(VulkanImage[][] images) {
            if(images == null) {
                return;
            }
            for(VulkanImage[] row : images) {
                if(row != null) {
                    closeImages(row);
                }
            }
        }
    }
}
