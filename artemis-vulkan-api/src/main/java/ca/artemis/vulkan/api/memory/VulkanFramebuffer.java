package ca.artemis.vulkan.api.memory;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkFramebufferCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Vulkan framebuffer handle together with its pixel dimensions.
 */
public class VulkanFramebuffer extends NativeResource {

    private final VulkanDevice device;
    private final long handle;
    private final int width;
    private final int height;

    private VulkanFramebuffer(VulkanDevice device, long handle, int width, int height) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = handle;
        this.width = width;
        this.height = height;
    }

    /**
     * Destroys the framebuffer.
     * <p>
     * Closing is idempotent. The framebuffer must not be referenced by pending GPU work and must be closed before its device.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyFramebuffer(device.getHandle(), handle, null);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    public int getWidth() {
        requireOpen();
        return width;
    }

    public int getHeight() {
        requireOpen();
        return height;
    }

    /**
     * Builder for a framebuffer with explicit attachments, dimensions, layer count, and render pass.
     */
    public static class Builder extends SingleUseBuilder {

        private final List<VulkanImageView> attachments = new ArrayList<>();
        private long renderPass;
        private int width;
        private int height;
        private int layers;

        /**
         * Creates the framebuffer after validating dimensions and attachments.
         *
         * @param device logical device used for creation
         * @return the constructed framebuffer
         * @throws IllegalStateException if required builder state is missing
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public VulkanFramebuffer build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");

            try(MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer pAttachments = stack.callocLong(attachments.size());
                for(int i = 0; i < attachments.size(); i++) {
                    pAttachments.put(i, attachments.get(i).getHandle());
                }

                VkFramebufferCreateInfo pCreateInfo = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO)
                    .pAttachments(pAttachments)
                    .renderPass(renderPass)
                    .width(width)
                    .height(height)
                    .layers(layers);

                LongBuffer pFramebuffer = stack.callocLong(1);
                int result = VK11.vkCreateFramebuffer(device.getHandle(), pCreateInfo, null, pFramebuffer);
                VulkanResult.check(result, "create framebuffer");
                return new VulkanFramebuffer(device, pFramebuffer.get(0), width, height);
            }
        }

        private void validate() {
            if(attachments.isEmpty()) {
                throw new IllegalStateException("Framebuffer requires at least one attachment");
            }
            if(attachments.stream().anyMatch(Objects::isNull)) {
                throw new IllegalStateException("Framebuffer attachments must not contain null");
            }
            if(renderPass == VK11.VK_NULL_HANDLE) {
                throw new IllegalStateException("Framebuffer render pass must be set");
            }
            if(width <= 0 || height <= 0) {
                throw new IllegalStateException("Framebuffer width and height must be positive");
            }
            if(layers <= 0) {
                throw new IllegalStateException("Framebuffer layer count must be positive");
            }
        }

        public Builder addAttachment(VulkanImageView imageView) {
            validateNotConsumed();
            attachments.add(Objects.requireNonNull(imageView, "imageView"));
            return this;
        }

        public Builder setRenderPass(long renderPass) {
            validateNotConsumed();
            if(renderPass == VK11.VK_NULL_HANDLE) {
                throw new IllegalArgumentException("Render pass must not be VK_NULL_HANDLE");
            }
            this.renderPass = renderPass;
            return this;
        }

        public Builder setWidth(int width) {
            validateNotConsumed();
            if(width <= 0) {
                throw new IllegalArgumentException("Framebuffer width must be positive");
            }
            this.width = width;
            return this;
        }

        public Builder setHeight(int height) {
            validateNotConsumed();
            if(height <= 0) {
                throw new IllegalArgumentException("Framebuffer height must be positive");
            }
            this.height = height;
            return this;
        }

        public Builder setLayers(int layers) {
            validateNotConsumed();
            if(layers <= 0) {
                throw new IllegalArgumentException("Framebuffer layer count must be positive");
            }
            this.layers = layers;
            return this;
        }
    }
}
