package ca.artemis.vulkan.api.framebuffer;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Immutable wrapper around a Vulkan render-pass handle.
 * <p>
 * Attachments and subpass structure are fixed when the render pass is built. The wrapper must be destroyed before its
 * logical device.
 */
public class RenderPass extends NativeResource {

    private final VulkanDevice device;
    private final long handle;
    private final int colorAttachmentCount;

    private RenderPass(VulkanDevice device, long handle, int colorAttachmentCount) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = handle;
        this.colorAttachmentCount = colorAttachmentCount;
    }

    /**
     * Destroys the render pass. Dependent framebuffers and pipelines must be closed first.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyRenderPass(device.getHandle(), handle, null);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    /**
     * Returns the number of color attachments in subpass zero.
     *
     * @return color attachment count
     */
    public int getColorAttachmentCount() {
        requireOpen();
        return colorAttachmentCount;
    }

    /**
     * Returns the number of subpasses in this render pass.
     * <p>
     * The current builder creates exactly one subpass; exposing the count keeps pipeline validation compatible with
     * future multi-subpass render-pass construction.
     *
     * @return subpass count
     */
    public int getSubpassCount() {
        requireOpen();
        return 1;
    }

    /**
     * Builder for a single-subpass render pass with zero or more color attachments and an optional depth attachment.
     */
    public static class Builder extends SingleUseBuilder {

        private final List<Attachment> colorAttachments = new ArrayList<>();
        private final List<Dependency> dependencies = new ArrayList<>();
        private Attachment depthAttachment;

        /**
         * Creates the Vulkan render pass after validating all attachment descriptions.
         *
         * @param device logical device used for creation
         * @return the constructed render pass
         * @throws IllegalStateException if required attachment state is missing
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public RenderPass build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");

            try(MemoryStack stack = MemoryStack.stackPush()) {
                int size = depthAttachment == null ? colorAttachments.size() : colorAttachments.size() + 1;
                VkAttachmentDescription.Buffer pAttachments = VkAttachmentDescription.calloc(size, stack);
                for(int i = 0; i < colorAttachments.size(); i++) {
                    buildAttachment(pAttachments.get(i), colorAttachments.get(i));
                }
                if(depthAttachment != null) {
                    buildAttachment(pAttachments.get(colorAttachments.size()), depthAttachment);
                }

                VkAttachmentReference.Buffer pColorAttachments = VkAttachmentReference.calloc(colorAttachments.size(), stack);
                for(int i = 0; i < colorAttachments.size(); i++) {
                    buildAttachmentReference(pColorAttachments.get(i), i, VK11.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                }

                VkAttachmentReference pDepthAttachment = null;
                if(depthAttachment != null) {
                    pDepthAttachment = VkAttachmentReference.calloc(stack);
                    buildAttachmentReference(pDepthAttachment, colorAttachments.size(), VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
                }

                //TODO : Externalize subpasses and subpasses dependencies
                VkSubpassDescription.Buffer pSubpasses = VkSubpassDescription.calloc(1, stack);
                pSubpasses.get(0)
                    .pipelineBindPoint(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(colorAttachments.size())
                    .pColorAttachments(pColorAttachments)
                    .pDepthStencilAttachment(pDepthAttachment);

                List<Dependency> effectiveDependencies = dependencies.isEmpty() ? defaultDependencies() : dependencies;
                VkSubpassDependency.Buffer pDependencies = VkSubpassDependency.calloc(effectiveDependencies.size(), stack);
                for(int i = 0; i < effectiveDependencies.size(); i++) {
                    Dependency dependency = effectiveDependencies.get(i);
                    pDependencies.get(i)
                        .srcSubpass(dependency.srcSubpass)
                        .dstSubpass(dependency.dstSubpass)
                        .srcStageMask(dependency.srcStageMask)
                        .srcAccessMask(dependency.srcAccessMask)
                        .dstStageMask(dependency.dstStageMask)
                        .dstAccessMask(dependency.dstAccessMask);
                }

                VkRenderPassCreateInfo pCreateInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(pAttachments)
                    .pSubpasses(pSubpasses)
                    .pDependencies(pDependencies);

                LongBuffer pRenderPass = stack.callocLong(1);
                int result = VK11.vkCreateRenderPass(device.getHandle(), pCreateInfo, null, pRenderPass);
                VulkanResult.check(result, "create render pass");
                return new RenderPass(device, pRenderPass.get(0), colorAttachments.size());
            }
        }

        private void validate() {
            if(colorAttachments.isEmpty() && depthAttachment == null) {
                throw new IllegalStateException("Render pass requires at least one attachment");
            }
            for(Attachment colorAttachment : colorAttachments) {
                colorAttachment.validate();
            }
            if(depthAttachment != null) {
                depthAttachment.validate();
            }
        }

        private List<Dependency> defaultDependencies() {
            int attachmentStages = 0;
            int attachmentWriteAccess = 0;
            int attachmentReadWriteAccess = 0;
            if(!colorAttachments.isEmpty()) {
                attachmentStages |= VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
                attachmentWriteAccess |= VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
                attachmentReadWriteAccess |= VK11.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            }
            if(depthAttachment != null) {
                attachmentStages |= VK11.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK11.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
                attachmentWriteAccess |= VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
                attachmentReadWriteAccess |= VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            }
            return List.of(
                new Dependency(VK11.VK_SUBPASS_EXTERNAL, 0, attachmentStages, 0, attachmentStages, attachmentReadWriteAccess),
                new Dependency(0, VK11.VK_SUBPASS_EXTERNAL, attachmentStages, attachmentWriteAccess, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, 0)
            );
        }

        private void buildAttachment(VkAttachmentDescription description, Attachment attachment) {
            description
                .format(attachment.getFormat())
                .samples(attachment.getSamples())
                .loadOp(attachment.getLoadOp())
                .storeOp(attachment.getStoreOp())
                .stencilLoadOp(attachment.getStencilLoadOp())
                .stencilStoreOp(attachment.getStencilStoreOp())
                .initialLayout(attachment.getInitialLayout())
                .finalLayout(attachment.getFinalLayout());
        }

        private void buildAttachmentReference(VkAttachmentReference reference, int index, int layout) {
            reference
                .attachment(index)
                .layout(layout);
        }

        public Builder addColorAttachment(Attachment attachment) {
            validateNotConsumed();
            colorAttachments.add(Objects.requireNonNull(attachment, "attachment"));
            return this;
        }

        public Builder setDepthAttachment(Attachment attachment) {
            validateNotConsumed();
            depthAttachment = Objects.requireNonNull(attachment, "attachment");
            return this;
        }

        /**
         * Adds an explicit subpass dependency. If any dependency is added, the builder uses only the explicit list
         * instead of its single-subpass color/depth defaults.
         *
         * @param dependency dependency description
         * @return this builder
         */
        public Builder addDependency(Dependency dependency) {
            validateNotConsumed();
            dependencies.add(Objects.requireNonNull(dependency, "dependency"));
            return this;
        }
    }

    /**
     * Immutable description of one subpass dependency.
     */
    public static final class Dependency {

        private final int srcSubpass;
        private final int dstSubpass;
        private final int srcStageMask;
        private final int srcAccessMask;
        private final int dstStageMask;
        private final int dstAccessMask;

        public Dependency(int srcSubpass, int dstSubpass, int srcStageMask, int srcAccessMask, int dstStageMask, int dstAccessMask) {
            if(srcStageMask == 0 || dstStageMask == 0) {
                throw new IllegalArgumentException("Dependency source and destination stage masks must not be zero");
            }
            this.srcSubpass = srcSubpass;
            this.dstSubpass = dstSubpass;
            this.srcStageMask = srcStageMask;
            this.srcAccessMask = srcAccessMask;
            this.dstStageMask = dstStageMask;
            this.dstAccessMask = dstAccessMask;
        }
    }

    /**
     * Mutable description of one render-pass attachment.
     * <p>
     * Format, load operation, store operation, and final layout must be explicitly configured before use.
     */
    public static class Attachment {

        private int format;
        private boolean formatSet;
        private int samples = VK11.VK_SAMPLE_COUNT_1_BIT;
        private int loadOp;
        private boolean loadOpSet;
        private int storeOp;
        private boolean storeOpSet;
        private int stencilLoadOp = VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        private int stencilStoreOp = VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE;
        private int initialLayout = VK11.VK_IMAGE_LAYOUT_UNDEFINED;
        private int finalLayout;
        private boolean finalLayoutSet;

        private void validate() {
            if(!formatSet || format == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalStateException("Attachment format must be set");
            }
            if(!loadOpSet) {
                throw new IllegalStateException("Attachment load operation must be set");
            }
            if(!storeOpSet) {
                throw new IllegalStateException("Attachment store operation must be set");
            }
            if(!finalLayoutSet) {
                throw new IllegalStateException("Attachment final layout must be set");
            }
        }

        public Attachment setFormat(int format) {
            if(format == VK11.VK_FORMAT_UNDEFINED) {
                throw new IllegalArgumentException("Attachment format must not be VK_FORMAT_UNDEFINED");
            }
            this.format = format;
            this.formatSet = true;
            return this;
        }

        private int getFormat() {
            return format;
        }

        public Attachment setSamples(int samples) {
            if(samples <= 0 || Integer.bitCount(samples) != 1) {
                throw new IllegalArgumentException("Attachment samples must be a single Vulkan sample-count bit");
            }
            this.samples = samples;
            return this;
        }

        private int getSamples() {
            return samples;
        }

        public Attachment setLoadOp(int loadOp) {
            this.loadOp = loadOp;
            this.loadOpSet = true;
            return this;
        }

        private int getLoadOp() {
            return loadOp;
        }

        public Attachment setStoreOp(int storeOp) {
            this.storeOp = storeOp;
            this.storeOpSet = true;
            return this;
        }

        private int getStoreOp() {
            return storeOp;
        }

        public Attachment setStencilLoadOp(int stencilLoadOp) {
            this.stencilLoadOp = stencilLoadOp;
            return this;
        }

        private int getStencilLoadOp() {
            return stencilLoadOp;
        }

        public Attachment setStencilStoreOp(int stencilStoreOp) {
            this.stencilStoreOp = stencilStoreOp;
            return this;
        }

        private int getStencilStoreOp() {
            return stencilStoreOp;
        }

        public Attachment setInitialLayout(int initialLayout) {
            this.initialLayout = initialLayout;
            return this;
        }

        private int getInitialLayout() {
            return initialLayout;
        }

        public Attachment setFinalLayout(int finalLayout) {
            this.finalLayout = finalLayout;
            this.finalLayoutSet = true;
            return this;
        }

        private int getFinalLayout() {
            return finalLayout;
        }
    }
}
