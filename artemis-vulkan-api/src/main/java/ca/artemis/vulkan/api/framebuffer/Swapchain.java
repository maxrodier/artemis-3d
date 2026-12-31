package ca.artemis.vulkan.api.framebuffer;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkSurfaceCapabilitiesKHR;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanSurface;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.vulkan.api.selector.CompositeAlphaSelector;
import ca.artemis.vulkan.api.synchronization.VulkanFence;
import ca.artemis.vulkan.api.synchronization.VulkanSemaphore;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Swapchain and its dependent image views and framebuffers.
 * <p>
 * Swapchain images themselves are owned by Vulkan, not by this wrapper. Destruction therefore releases image views
 * and framebuffers first and then destroys the swapchain handle. No allocated image wrappers exist for swapchain images.
 */
public class Swapchain extends NativeResource {

    private final VulkanDevice device;
    private final VulkanSurface surface;
    private final long handle;
    private final long[] imageHandles;
    private final VulkanImageView[] imageViews;
    private final VulkanFramebuffer[] framebuffers;

    private Swapchain(VulkanDevice device, VulkanSurface surface, long handle, long[] imageHandles, VulkanImageView[] imageViews, VulkanFramebuffer[] framebuffers) {
        this.device = Objects.requireNonNull(device, "device");
        this.surface = Objects.requireNonNull(surface, "surface");
        this.handle = handle;
        this.imageHandles = imageHandles.clone();
        this.imageViews = imageViews.clone();
        this.framebuffers = framebuffers.clone();
    }

    /**
     * Destroys framebuffers, image views, and finally the swapchain.
     * <p>
     * Closing is idempotent. The swapchain and its dependent resources must not be referenced by pending GPU work.
     */
    @Override
    protected void closeResource() {
        for(VulkanFramebuffer framebuffer : framebuffers) {
            framebuffer.close();
        }
        for(VulkanImageView imageView : imageViews) {
            imageView.close();
        }
        KHRSwapchain.vkDestroySwapchainKHR(device.getHandle(), handle, null);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }


    /**
     * Acquires the next swapchain image using Vulkan's explicit semaphore/fence signaling contract.
     * <p>
     * At least one synchronization primitive must be supplied. Timeout, not-ready, suboptimal, and out-of-date results
     * are returned as typed outcomes; other Vulkan errors throw {@link ca.artemis.vulkan.api.error.VulkanException}.
     *
     * @param timeoutNanoseconds acquisition timeout in nanoseconds, or {@code ~0L} for an indefinite wait
     * @param semaphore semaphore signaled when the image is available, or null
     * @param fence fence signaled when the image is available, or null
     * @return typed acquisition outcome and image index when one was acquired
     */
    public SwapchainImageAcquisition acquireNextImage(long timeoutNanoseconds, VulkanSemaphore semaphore, VulkanFence fence) {
        requireOpen();
        if(semaphore == null && fence == null) {
            throw new IllegalArgumentException("Swapchain acquisition requires a semaphore, a fence, or both");
        }
        try(MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pImageIndex = stack.callocInt(1);
            int result = KHRSwapchain.vkAcquireNextImageKHR(
                device.getHandle(),
                handle,
                timeoutNanoseconds,
                semaphore == null ? VK11.VK_NULL_HANDLE : semaphore.getHandle(),
                fence == null ? VK11.VK_NULL_HANDLE : fence.getHandle(),
                pImageIndex
            );
            VulkanResult.checkOneOf(
                result,
                "acquire next swapchain image",
                VK11.VK_SUCCESS,
                KHRSwapchain.VK_SUBOPTIMAL_KHR,
                VK11.VK_TIMEOUT,
                VK11.VK_NOT_READY,
                KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR
            );
            return switch(result) {
                case VK11.VK_SUCCESS -> new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.ACQUIRED, pImageIndex.get(0));
                case KHRSwapchain.VK_SUBOPTIMAL_KHR -> new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.SUBOPTIMAL, pImageIndex.get(0));
                case VK11.VK_TIMEOUT -> new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.TIMEOUT, -1);
                case VK11.VK_NOT_READY -> new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.NOT_READY, -1);
                case KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR -> new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.OUT_OF_DATE, -1);
                default -> throw new IllegalStateException("Accepted swapchain acquisition result is not mapped: " + result);
            };
        }
    }

    /**
     * Returns the surface this swapchain was created for without transferring ownership.
     *
     * @return owning Vulkan surface wrapper
     */
    public VulkanSurface getSurface() {
        requireOpen();
        return surface;
    }

    /**
     * Returns the raw swapchain image handle at the supplied index without transferring ownership.
     * <p>
     * The handle remains owned by the swapchain and must not be destroyed directly. It is intended for operations such
     * as layout transitions and readback copies.
     *
     * @param index swapchain image index
     * @return raw Vulkan image handle
     */
    public long getImageHandle(int index) {
        requireOpen();
        return imageHandles[index];
    }

    /**
     * Returns the number of images owned by the swapchain.
     *
     * @return swapchain image count
     */
    public int getImageCount() {
        requireOpen();
        return imageHandles.length;
    }

    /**
     * Returns the number of framebuffers owned by the swapchain.
     *
     * @return framebuffer count
     */
    public int getFramebufferCount() {
        requireOpen();
        return framebuffers.length;
    }

    /**
     * Returns the framebuffer at the supplied index without exposing the mutable backing array. The returned object is
     * owned by this swapchain and must not be closed independently.
     *
     * @param index framebuffer index
     * @return framebuffer wrapper
     */
    public VulkanFramebuffer getFramebuffer(int index) {
        requireOpen();
        return framebuffers[index];
    }

    /**
     * Returns the image view at the supplied index without exposing the mutable backing array. The returned object is
     * owned by this swapchain and must not be closed independently.
     *
     * @param index image-view index
     * @return image-view wrapper
     */
    public VulkanImageView getImageView(int index) {
        requireOpen();
        return imageViews[index];
    }

    /**
     * Builder for a swapchain and all of its dependent image views and framebuffers.
     * <p>
     * Construction is rollback-safe: if dependent-resource creation fails, previously created dependents and the new
     * swapchain handle are destroyed before the failure is propagated.
     */
    public static class Builder extends SingleUseBuilder {

        private VulkanSurface surface;
        private RenderPass renderPass;
        private SurfaceSupportDetails surfaceSupportDetails;
        private int imageUsage = VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        private int presentMode = -1;
        private int compositeAlpha = -1;
        private Swapchain oldSwapchain;

        /**
         * Creates the swapchain and its dependent resources.
         *
         * @param device logical device used for creation
         * @return a fully constructed swapchain wrapper
         * @throws IllegalStateException if required builder state is missing
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation or image retrieval fails
         */
        public Swapchain build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");

            validateAgainstSurfaceCapabilities();
            long handle = createHandle(device, surface, surfaceSupportDetails, imageUsage, effectivePresentMode(), effectiveCompositeAlpha(), oldSwapchain);
            VulkanImageView[] imageViews = null;
            VulkanFramebuffer[] framebuffers = null;
            try {
                long[] imageHandles = fetchImageHandles(device, handle);
                imageViews = createImageViews(device, imageHandles, surfaceSupportDetails);
                framebuffers = createFramebuffers(device, imageViews, renderPass, surfaceSupportDetails);

                return new Swapchain(device, surface, handle, imageHandles, imageViews, framebuffers);
            } catch(RuntimeException | Error e) {
                if(framebuffers != null) {
                    for(VulkanFramebuffer framebuffer : framebuffers) {
                        if(framebuffer != null) {
                            framebuffer.close();
                        }
                    }
                }
                if(imageViews != null) {
                    for(VulkanImageView imageView : imageViews) {
                        if(imageView != null) {
                            imageView.close();
                        }
                    }
                }
                KHRSwapchain.vkDestroySwapchainKHR(device.getHandle(), handle, null);
                throw e;
            }
        }

        private void validate() {
            if(surface == null) {
                throw new IllegalStateException("Swapchain surface must be set");
            }
            if(renderPass == null) {
                throw new IllegalStateException("Swapchain render pass must be set");
            }
            if(surfaceSupportDetails == null) {
                throw new IllegalStateException("Swapchain surface support details must be set");
            }
            if((imageUsage & VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT) == 0) {
                throw new IllegalStateException("Swapchain image usage must include VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT");
            }
            if(oldSwapchain != null) {
                if(oldSwapchain.isClosed()) {
                    throw new IllegalStateException("Old swapchain must not be closed");
                }
                if(oldSwapchain.getSurface() != surface) {
                    throw new IllegalStateException("Old swapchain must belong to the same surface");
                }
            }
        }

        public Builder setVulkanSurface(VulkanSurface surface) {
            validateNotConsumed();
            this.surface = Objects.requireNonNull(surface, "surface");
            return this;
        }

        public Builder setRenderPass(RenderPass renderPass) {
            validateNotConsumed();
            this.renderPass = Objects.requireNonNull(renderPass, "renderPass");
            return this;
        }

        public Builder setSurfaceSupportDetails(SurfaceSupportDetails surfaceSupportDetails) {
            validateNotConsumed();
            this.surfaceSupportDetails = Objects.requireNonNull(surfaceSupportDetails, "surfaceSupportDetails");
            return this;
        }

        /**
         * Supplies the previous swapchain being replaced. The builder does not take ownership of it; the caller remains
         * responsible for closing it after the replacement has been committed.
         *
         * @param oldSwapchain previous swapchain for the same surface, or null for initial creation
         * @return this builder
         */
        public Builder setOldSwapchain(Swapchain oldSwapchain) {
            validateNotConsumed();
            this.oldSwapchain = oldSwapchain;
            return this;
        }

        /**
         * Sets the exact Vulkan image-usage mask requested for swapchain images.
         * <p>
         * The mask must include {@link VK11#VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT}. Callers should intersect additional
         * usage bits with the surface's supported usage flags before requesting them.
         *
         * @param imageUsage Vulkan image-usage bitmask
         * @return this builder
         */
        public Builder setImageUsage(int imageUsage) {
            validateNotConsumed();
            if(imageUsage == 0) {
                throw new IllegalArgumentException("Swapchain image usage must not be zero");
            }
            this.imageUsage = imageUsage;
            return this;
        }

        /**
         * Overrides the present mode selected in the surface-support snapshot.
         *
         * @param presentMode Vulkan present mode; it must be supported by the surface
         * @return this builder
         */
        public Builder setPresentMode(int presentMode) {
            validateNotConsumed();
            this.presentMode = presentMode;
            return this;
        }

        /**
         * Overrides the default composite-alpha selection.
         *
         * @param compositeAlpha exactly one Vulkan composite-alpha bit supported by the surface
         * @return this builder
         */
        public Builder setCompositeAlpha(int compositeAlpha) {
            validateNotConsumed();
            if(compositeAlpha <= 0 || Integer.bitCount(compositeAlpha) != 1) {
                throw new IllegalArgumentException("Composite alpha must be exactly one Vulkan composite-alpha bit");
            }
            this.compositeAlpha = compositeAlpha;
            return this;
        }

        private void validateAgainstSurfaceCapabilities() {
            int supportedUsage = surfaceSupportDetails.getSurfaceCapabilities().supportedUsageFlags();
            int unsupportedUsage = imageUsage & ~supportedUsage;
            if(unsupportedUsage != 0) {
                throw new IllegalStateException("Swapchain image usage contains bits unsupported by the surface: 0x" + Integer.toHexString(unsupportedUsage));
            }
            if(surfaceSupportDetails.getSurfaceFormat().format() == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalStateException("Swapchain surface format must not be VK_FORMAT_UNDEFINED");
            }
            if(surfaceSupportDetails.getSurfaceExtent().width() == 0 || surfaceSupportDetails.getSurfaceExtent().height() == 0) {
                throw new IllegalStateException("Swapchain surface extent must not be zero-sized");
            }
            if(!surfaceSupportDetails.supportsPresentMode(effectivePresentMode())) {
                throw new IllegalStateException("Swapchain present mode is not supported by the surface: " + effectivePresentMode());
            }
            int supportedCompositeAlpha = surfaceSupportDetails.getSurfaceCapabilities().supportedCompositeAlpha();
            if((supportedCompositeAlpha & effectiveCompositeAlpha()) == 0) {
                throw new IllegalStateException("Swapchain composite alpha is not supported by the surface: " + effectiveCompositeAlpha());
            }
        }

        private int effectivePresentMode() {
            return presentMode == -1 ? surfaceSupportDetails.getSurfacePresentMode() : presentMode;
        }

        private int effectiveCompositeAlpha() {
            if(compositeAlpha != -1) {
                return compositeAlpha;
            }
            return CompositeAlphaSelector.select(surfaceSupportDetails.getSurfaceCapabilities().supportedCompositeAlpha());
        }

        private long createHandle(VulkanDevice device, VulkanSurface surface, SurfaceSupportDetails surfaceSupportDetails, int imageUsage, int presentMode, int compositeAlpha, Swapchain oldSwapchain) {
            VkSurfaceCapabilitiesKHR surfaceCapabilities = surfaceSupportDetails.getSurfaceCapabilities();
            int minImageCount = surfaceCapabilities.minImageCount() + 1;
            if(surfaceCapabilities.maxImageCount() > 0 && minImageCount > surfaceCapabilities.maxImageCount()) {
                minImageCount = surfaceCapabilities.maxImageCount();
            }

            try(MemoryStack stack = MemoryStack.stackPush()) {
                VkSwapchainCreateInfoKHR pCreateInfo = VkSwapchainCreateInfoKHR.calloc(stack)
                    .sType(KHRSwapchain.VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR)
                    .surface(surface.getHandle())
                    .minImageCount(minImageCount)
                    .imageFormat(surfaceSupportDetails.getSurfaceFormat().format())
                    .imageColorSpace(surfaceSupportDetails.getSurfaceFormat().colorSpace())
                    .imageExtent(surfaceSupportDetails.getSurfaceExtent())
                    .imageArrayLayers(1)
                    .imageUsage(imageUsage)
                    .preTransform(surfaceCapabilities.currentTransform())
                    .compositeAlpha(compositeAlpha)
                    .presentMode(presentMode)
                    .clipped(true)
                    .oldSwapchain(oldSwapchain == null ? VK11.VK_NULL_HANDLE : oldSwapchain.getHandle());

                if(device.getGraphicsQueueFamilyIndex() == device.getPresentQueueFamilyIndex()) {
                    pCreateInfo.imageSharingMode(VK11.VK_SHARING_MODE_EXCLUSIVE);
                } else {
                    pCreateInfo
                        .imageSharingMode(VK11.VK_SHARING_MODE_CONCURRENT)
                        .pQueueFamilyIndices(stack.ints(device.getGraphicsQueueFamilyIndex(), device.getPresentQueueFamilyIndex()));
                }

                LongBuffer pSwapchain = stack.callocLong(1);
                VulkanResult.check(
                    KHRSwapchain.vkCreateSwapchainKHR(device.getHandle(), pCreateInfo, null, pSwapchain),
                    "create swapchain"
                );
                return pSwapchain.get(0);
            }
        }

        private long[] fetchImageHandles(VulkanDevice device, long swapchain) {
            try(MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer pSwapchainImageCount = stack.callocInt(1);
                VulkanResult.check(
                    KHRSwapchain.vkGetSwapchainImagesKHR(device.getHandle(), swapchain, pSwapchainImageCount, null),
                    "count swapchain images"
                );
                if(pSwapchainImageCount.get(0) == 0) {
                    throw new IllegalStateException("Swapchain reports zero images");
                }

                LongBuffer pSwapchainImages = stack.callocLong(pSwapchainImageCount.get(0));
                VulkanResult.check(
                    KHRSwapchain.vkGetSwapchainImagesKHR(device.getHandle(), swapchain, pSwapchainImageCount, pSwapchainImages),
                    "fetch swapchain images"
                );

                long[] imageHandles = new long[pSwapchainImageCount.get(0)];
                for(int i = 0; i < imageHandles.length; i++) {
                    imageHandles[i] = pSwapchainImages.get(i);
                }
                return imageHandles;
            }
        }

        private VulkanImageView[] createImageViews(VulkanDevice device, long[] imageHandles, SurfaceSupportDetails surfaceSupportDetails) {
            VulkanImageView[] imageViews = new VulkanImageView[imageHandles.length];
            int createdCount = 0;
            try {
                for(int i = 0; i < imageViews.length; i++) {
                    imageViews[i] = new VulkanImageView.Builder()
                        .setImage(imageHandles[i])
                        .setFormat(surfaceSupportDetails.getSurfaceFormat().format())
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

        private VulkanFramebuffer[] createFramebuffers(VulkanDevice device, VulkanImageView[] imageViews, RenderPass renderPass, SurfaceSupportDetails surfaceSupportDetails) {
            VulkanFramebuffer[] framebuffers = new VulkanFramebuffer[imageViews.length];
            int createdCount = 0;
            try {
                for(int i = 0; i < framebuffers.length; i++) {
                    framebuffers[i] = new VulkanFramebuffer.Builder()
                        .addAttachment(imageViews[i])
                        .setRenderPass(renderPass.getHandle())
                        .setWidth(surfaceSupportDetails.getSurfaceExtent().width())
                        .setHeight(surfaceSupportDetails.getSurfaceExtent().height())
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
    }
}
