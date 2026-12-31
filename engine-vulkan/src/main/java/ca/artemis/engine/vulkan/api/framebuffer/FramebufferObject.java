package ca.artemis.engine.vulkan.api.framebuffer;

import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.vulkan.api.context.VulkanContext;
import ca.artemis.engine.vulkan.api.context.VulkanDevice;
import ca.artemis.engine.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.engine.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.engine.vulkan.api.memory.VulkanImage;
import ca.artemis.engine.vulkan.api.memory.VulkanImageView;

public class FramebufferObject {

    protected final VulkanImage[] images;
    protected final VulkanImageView[] imageViews;
    protected final VulkanFramebuffer[] framebuffers;
    protected final VulkanImage[] depthImages;
    protected final VulkanImageView[] depthImageViews;
    protected VulkanImage[][] extraImages = new VulkanImage[0][];       // [extra][frame]
    protected VulkanImageView[][] extraImageViews = new VulkanImageView[0][];

    public VulkanImageView getExtraImageView(int extra, int frame) {
        return extraImageViews[extra][frame];
    }

    protected FramebufferObject(VulkanImage[] images, VulkanImageView[] imageViews, VulkanFramebuffer[] framebuffers,
                                VulkanImage[] depthImages, VulkanImageView[] depthImageViews) {
        this.images = images;
        this.imageViews = imageViews;
        this.framebuffers = framebuffers;
        this.depthImages = depthImages;
        this.depthImageViews = depthImageViews;
    }

    public void destroy(VulkanDevice device, VulkanMemoryAllocator memoryAllocator) {
        for(VulkanFramebuffer framebuffer : framebuffers) {
            framebuffer.destroy(device);
        }

        for(VulkanImageView imageView : imageViews) {
            imageView.destroy(device);
        }

        for(VulkanImage image : images) {
            image.destroy(memoryAllocator);
        }

        for (VulkanImageView[] row : extraImageViews) for (VulkanImageView v : row) v.destroy(device);
        for (VulkanImage[] row : extraImages) for (VulkanImage im : row) im.destroy(memoryAllocator);
        if (depthImageViews != null) {
            for(VulkanImageView imageView : depthImageViews) {
                imageView.destroy(device);
            }
        }
        if (depthImages != null) {
            for(VulkanImage image : depthImages) {
                image.destroy(memoryAllocator);
            }
        }
    }

    public VulkanImage[] getImages() {
        return images;
    }

    public VulkanImage getImage(int index) {
        return images[index];
    }

    public VulkanImageView[] getImageViews() {
        return imageViews;
    }

    public VulkanImageView getImageView(int index) {
        return imageViews[index];
    }

    public VulkanFramebuffer[] getFramebuffers() {
        return framebuffers;
    }

    public VulkanFramebuffer getFramebuffer(int index) {
        return framebuffers[index];
    }

    public VulkanImageView getDepthImageView(int index) {
        return depthImageViews == null ? null : depthImageViews[index];
    }

    public static class Builder {

        //TODO: Support more attachements types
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
        private int depthFormat;
        private final java.util.List<Integer> extraFormats = new java.util.ArrayList<>();

        /** Additional color attachments (after the primary one, before depth); usable as input attachments. */
        public Builder addExtraColorAttachment(int format) {
            extraFormats.add(format);
            return this;
        }

        public FramebufferObject build(VulkanDevice device, VulkanMemoryAllocator memoryAllocator) {
            VulkanImage[] images = createImages(memoryAllocator);
            VulkanImageView[] imageViews = createImageViews(device, images);
            VulkanImage[] depthImages = depthFormat != 0 ? createDepthImages(memoryAllocator) : null;
            VulkanImageView[] depthImageViews = depthImages != null ? createDepthImageViews(device, depthImages) : null;
            int frames = VulkanContext.MAX_FRAMES_IN_FLIGHT;
            VulkanImage[][] extraImages = new VulkanImage[extraFormats.size()][frames];
            VulkanImageView[][] extraViews = new VulkanImageView[extraFormats.size()][frames];
            for (int e = 0; e < extraFormats.size(); e++) {
                for (int f = 0; f < frames; f++) {
                    extraImages[e][f] = new VulkanImage.Builder()
                        .setExtentWidth(width).setExtentHeight(height).setFormat(extraFormats.get(e))
                        .setUsage(VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
                        .build(memoryAllocator);
                    extraViews[e][f] = new VulkanImageView.Builder()
                        .setImage(extraImages[e][f].getHandle()).setFormat(extraFormats.get(e))
                        .setComponentR(VK11.VK_COMPONENT_SWIZZLE_R).setComponentG(VK11.VK_COMPONENT_SWIZZLE_G)
                        .setComponentB(VK11.VK_COMPONENT_SWIZZLE_B).setComponentA(VK11.VK_COMPONENT_SWIZZLE_A)
                        .build(device);
                }
            }
            VulkanFramebuffer[] framebuffers = createFramebuffers(device, imageViews, depthImageViews, extraViews);

            FramebufferObject fbo = new FramebufferObject(images, imageViews, framebuffers, depthImages, depthImageViews);
            fbo.extraImages = extraImages;
            fbo.extraImageViews = extraViews;
            return fbo;
        }

        public Builder setRenderPass(RenderPass renderPass) {
            this.renderPass = renderPass;
            return this;
        }

        public Builder setWidth(int width) {
            this.width = width;
            return this;
        }

        public Builder setHeight(int height) {
            this.height = height;
            return this;
        }

        public Builder setFormat(int format) {
            this.format = format;
            return this;
        }

        public Builder setDepthFormat(int depthFormat) {
            this.depthFormat = depthFormat;
            return this;
        }

        private VulkanImage[] createImages(VulkanMemoryAllocator memoryAllocator) {
            VulkanImage[] images = new VulkanImage[VulkanContext.MAX_FRAMES_IN_FLIGHT];
            for(int i = 0; i < images.length; i++) {
                images[i] = new VulkanImage.Builder()
                    .setExtentWidth(width)
                    .setExtentHeight(height)
                    .setFormat(format)
                    .setUsage(VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT | VK11.VK_IMAGE_USAGE_STORAGE_BIT | VK11.VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
                    .build(memoryAllocator);
            }
            return images;
        }

        private VulkanImageView[] createImageViews(VulkanDevice device, VulkanImage[] images) {
            VulkanImageView[] imageViews = new VulkanImageView[VulkanContext.MAX_FRAMES_IN_FLIGHT];
            for(int i = 0; i < imageViews.length; i++) {
                imageViews[i] = new VulkanImageView.Builder()
                    .setImage(images[i].getHandle())
                    .setFormat(format)
                    .setComponentR(VK11.VK_COMPONENT_SWIZZLE_R)
                    .setComponentG(VK11.VK_COMPONENT_SWIZZLE_G)
                    .setComponentB(VK11.VK_COMPONENT_SWIZZLE_B)
                    .setComponentA(VK11.VK_COMPONENT_SWIZZLE_A)
                    .build(device);
            }
            return imageViews;
        }

        private VulkanImage[] createDepthImages(VulkanMemoryAllocator memoryAllocator) {
            VulkanImage[] images = new VulkanImage[VulkanContext.MAX_FRAMES_IN_FLIGHT];
            for(int i = 0; i < images.length; i++) {
                images[i] = new VulkanImage.Builder()
                    .setExtentWidth(width)
                    .setExtentHeight(height)
                    .setFormat(depthFormat)
                    .setUsage(VK11.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_INPUT_ATTACHMENT_BIT)
                    .build(memoryAllocator);
            }
            return images;
        }

        private VulkanImageView[] createDepthImageViews(VulkanDevice device, VulkanImage[] images) {
            VulkanImageView[] imageViews = new VulkanImageView[VulkanContext.MAX_FRAMES_IN_FLIGHT];
            for(int i = 0; i < imageViews.length; i++) {
                imageViews[i] = new VulkanImageView.Builder()
                    .setImage(images[i].getHandle())
                    .setFormat(depthFormat)
                    .setAspectMask(VK11.VK_IMAGE_ASPECT_DEPTH_BIT)
                    .build(device);
            }
            return imageViews;
        }

        private VulkanFramebuffer[] createFramebuffers(VulkanDevice device, VulkanImageView[] imageViews, VulkanImageView[] depthImageViews, VulkanImageView[][] extraViews) {
            VulkanFramebuffer[] framebuffers = new VulkanFramebuffer[VulkanContext.MAX_FRAMES_IN_FLIGHT];
            for(int i = 0; i < framebuffers.length; i++) {
                VulkanFramebuffer.Builder fb = new VulkanFramebuffer.Builder()
                    .addAttachement(imageViews[i])
                    .setRenderPass(renderPass.getHandle())
                    .setWidth(width)
                    .setHeight(height)
                    .setLayers(1);
                for (VulkanImageView[] row : extraViews) fb.addAttachement(row[i]);
                if (depthImageViews != null) {
                    fb.addAttachement(depthImageViews[i]);
                }
                framebuffers[i] = fb.build(device);
            }
            return framebuffers;
        }
    }
}
