package ca.artemis.vulkan.api.framebuffer;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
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
 * Attachments, subpass structure, and dependencies are fixed when the render pass is built. The wrapper must be
 * destroyed before its logical device.
 */
public class RenderPass extends NativeResource {

    private final VulkanDevice device;
    private final long handle;
    private final int[] colorAttachmentCounts;

    private RenderPass(VulkanDevice device, long handle, int[] colorAttachmentCounts) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = handle;
        this.colorAttachmentCounts = colorAttachmentCounts.clone();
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
        return getColorAttachmentCount(0);
    }

    /**
     * Returns the number of color attachments used by one subpass.
     *
     * @param subpass subpass index
     * @return color attachment count for that subpass
     */
    public int getColorAttachmentCount(int subpass) {
        requireOpen();
        if(subpass < 0 || subpass >= colorAttachmentCounts.length) {
            throw new IllegalArgumentException("Subpass " + subpass + " is outside the render-pass subpass count " + colorAttachmentCounts.length);
        }
        return colorAttachmentCounts[subpass];
    }

    /**
     * Returns the number of subpasses in this render pass.
     *
     * @return subpass count
     */
    public int getSubpassCount() {
        requireOpen();
        return colorAttachmentCounts.length;
    }

    /**
     * Builder for a render pass with zero or more color attachments, an optional depth attachment, and either a
     * conventional single subpass or an explicitly configured multi-subpass graph.
     */
    public static class Builder extends SingleUseBuilder {

        private final List<Attachment> colorAttachments = new ArrayList<>();
        private final List<Dependency> dependencies = new ArrayList<>();
        private final List<Subpass> subpasses = new ArrayList<>();
        private Attachment depthAttachment;

        /**
         * Creates the Vulkan render pass after validating attachment descriptions, subpass references, and dependencies.
         *
         * @param device logical device used for creation
         * @return the constructed render pass
         * @throws IllegalStateException if required attachment state is missing or inconsistent
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public RenderPass build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");

            try(MemoryStack stack = MemoryStack.stackPush()) {
                int attachmentCount = depthAttachment == null ? colorAttachments.size() : colorAttachments.size() + 1;
                VkAttachmentDescription.Buffer pAttachments = VkAttachmentDescription.calloc(attachmentCount, stack);
                for(int i = 0; i < colorAttachments.size(); i++) {
                    buildAttachment(pAttachments.get(i), colorAttachments.get(i));
                }
                if(depthAttachment != null) {
                    buildAttachment(pAttachments.get(colorAttachments.size()), depthAttachment);
                }

                boolean explicitSubpasses = !subpasses.isEmpty();
                List<Subpass> effectiveSubpasses = explicitSubpasses ? subpasses : List.of(defaultSubpass());
                VkSubpassDescription.Buffer pSubpasses = VkSubpassDescription.calloc(effectiveSubpasses.size(), stack);
                int[] colorAttachmentCounts = new int[effectiveSubpasses.size()];
                for(int i = 0; i < effectiveSubpasses.size(); i++) {
                    Subpass subpass = effectiveSubpasses.get(i);
                    colorAttachmentCounts[i] = subpass.getColorAttachments().length;

                    VkAttachmentReference.Buffer pColorAttachments = null;
                    if(subpass.getColorAttachments().length != 0) {
                        pColorAttachments = VkAttachmentReference.calloc(subpass.getColorAttachments().length, stack);
                        for(int c = 0; c < subpass.getColorAttachments().length; c++) {
                            buildAttachmentReference(pColorAttachments.get(c), subpass.getColorAttachments()[c], VK11.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                        }
                    }

                    VkAttachmentReference.Buffer pInputAttachments = null;
                    if(subpass.getInputAttachments().length != 0) {
                        pInputAttachments = VkAttachmentReference.calloc(subpass.getInputAttachments().length, stack);
                        for(int c = 0; c < subpass.getInputAttachments().length; c++) {
                            int attachmentIndex = subpass.getInputAttachments()[c];
                            boolean depthInput = depthAttachment != null && attachmentIndex == colorAttachments.size();
                            buildAttachmentReference(pInputAttachments.get(c), attachmentIndex,
                                depthInput ? VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL : VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                        }
                    }

                    VkAttachmentReference pDepthAttachment = null;
                    if(subpass.getDepthMode() != Subpass.DepthMode.NONE) {
                        pDepthAttachment = VkAttachmentReference.calloc(stack);
                        buildAttachmentReference(pDepthAttachment, colorAttachments.size(), subpass.getDepthMode() == Subpass.DepthMode.READ_WRITE
                            ? VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                            : VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL);
                    }

                    VkSubpassDescription description = pSubpasses.get(i)
                        .pipelineBindPoint(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS)
                        .pDepthStencilAttachment(pDepthAttachment);
                    if(pColorAttachments != null) {
                        description.colorAttachmentCount(subpass.getColorAttachments().length)
                            .pColorAttachments(pColorAttachments);
                    }
                    if(pInputAttachments != null) {
                        description.pInputAttachments(pInputAttachments);
                    }
                }

                List<Dependency> effectiveDependencies = dependencies.isEmpty() && !explicitSubpasses ? defaultDependencies() : dependencies;
                VkSubpassDependency.Buffer pDependencies = VkSubpassDependency.calloc(effectiveDependencies.size(), stack);
                for(int i = 0; i < effectiveDependencies.size(); i++) {
                    Dependency dependency = effectiveDependencies.get(i);
                    pDependencies.get(i)
                        .srcSubpass(dependency.srcSubpass)
                        .dstSubpass(dependency.dstSubpass)
                        .srcStageMask(dependency.srcStageMask)
                        .srcAccessMask(dependency.srcAccessMask)
                        .dstStageMask(dependency.dstStageMask)
                        .dstAccessMask(dependency.dstAccessMask)
                        .dependencyFlags(dependency.dependencyFlags);
                }

                VkRenderPassCreateInfo pCreateInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(pAttachments)
                    .pSubpasses(pSubpasses)
                    .pDependencies(pDependencies);

                LongBuffer pRenderPass = stack.callocLong(1);
                int result = VK11.vkCreateRenderPass(device.getHandle(), pCreateInfo, null, pRenderPass);
                VulkanResult.check(result, "create render pass");
                return new RenderPass(device, pRenderPass.get(0), colorAttachmentCounts);
            }
        }

        private Subpass defaultSubpass() {
            int[] colors = new int[colorAttachments.size()];
            for(int i = 0; i < colors.length; i++) {
                colors[i] = i;
            }
            return new Subpass(colors, new int[0], depthAttachment == null ? Subpass.DepthMode.NONE : Subpass.DepthMode.READ_WRITE);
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

            int attachmentCount = colorAttachments.size() + (depthAttachment == null ? 0 : 1);
            int depthIndex = colorAttachments.size();
            for(int subpassIndex = 0; subpassIndex < subpasses.size(); subpassIndex++) {
                Subpass subpass = subpasses.get(subpassIndex);
                for(int color : subpass.getColorAttachments()) {
                    if(color < 0 || color >= colorAttachments.size()) {
                        throw new IllegalStateException("Subpass " + subpassIndex + " references color attachment " + color
                            + " outside the color attachment count " + colorAttachments.size());
                    }
                }
                for(int input : subpass.getInputAttachments()) {
                    if(input < 0 || input >= attachmentCount) {
                        throw new IllegalStateException("Subpass " + subpassIndex + " references input attachment " + input
                            + " outside the attachment count " + attachmentCount);
                    }
                    if(contains(subpass.getColorAttachments(), input)) {
                        throw new IllegalStateException("Subpass " + subpassIndex + " uses attachment " + input
                            + " as both color and input");
                    }
                }
                if(subpass.getDepthMode() != Subpass.DepthMode.NONE && depthAttachment == null) {
                    throw new IllegalStateException("Subpass " + subpassIndex + " uses depth but the render pass has no depth attachment");
                }
                if(subpass.getDepthMode() != Subpass.DepthMode.NONE && contains(subpass.getInputAttachments(), depthIndex)
                    && subpass.getDepthMode() == Subpass.DepthMode.READ_WRITE) {
                    throw new IllegalStateException("Subpass " + subpassIndex + " cannot use depth as read-write attachment and input simultaneously");
                }
                if(hasDuplicates(subpass.getColorAttachments())) {
                    throw new IllegalStateException("Subpass " + subpassIndex + " contains duplicate color attachment references");
                }
                if(hasDuplicates(subpass.getInputAttachments())) {
                    throw new IllegalStateException("Subpass " + subpassIndex + " contains duplicate input attachment references");
                }
            }

            int subpassCount = Math.max(1, subpasses.size());
            for(Dependency dependency : dependencies) {
                validateDependencySubpass(dependency.srcSubpass, subpassCount, "source");
                validateDependencySubpass(dependency.dstSubpass, subpassCount, "destination");
            }
        }

        private static void validateDependencySubpass(int subpass, int subpassCount, String endpoint) {
            if(subpass != VK11.VK_SUBPASS_EXTERNAL && (subpass < 0 || subpass >= subpassCount)) {
                throw new IllegalStateException("Dependency " + endpoint + " subpass " + subpass
                    + " is outside the subpass count " + subpassCount);
            }
        }

        private static boolean contains(int[] values, int wanted) {
            for(int value : values) {
                if(value == wanted) {
                    return true;
                }
            }
            return false;
        }

        private static boolean hasDuplicates(int[] values) {
            for(int i = 0; i < values.length; i++) {
                for(int j = i + 1; j < values.length; j++) {
                    if(values[i] == values[j]) {
                        return true;
                    }
                }
            }
            return false;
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
         * Adds an explicit subpass. Adding at least one subpass switches the builder from its conventional
         * single-subpass mode to the explicit subpass list.
         *
         * @param subpass immutable subpass description
         * @return this builder
         */
        public Builder addSubpass(Subpass subpass) {
            validateNotConsumed();
            subpasses.add(Objects.requireNonNull(subpass, "subpass"));
            return this;
        }

        /**
         * Adds an explicit subpass dependency. In single-subpass mode, adding any dependency replaces the default
         * dependency pair. In explicit multi-subpass mode, only the explicit dependency list is used.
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
     * Immutable description of one subpass.
     */
    public static final class Subpass {

        private final int[] colorAttachments;
        private final int[] inputAttachments;
        private final DepthMode depthMode;

        public Subpass(int[] colorAttachments, int[] inputAttachments, DepthMode depthMode) {
            this.colorAttachments = Objects.requireNonNull(colorAttachments, "colorAttachments").clone();
            this.inputAttachments = Objects.requireNonNull(inputAttachments, "inputAttachments").clone();
            this.depthMode = Objects.requireNonNull(depthMode, "depthMode");
        }

        public int[] getColorAttachments() {
            return colorAttachments.clone();
        }

        public int[] getInputAttachments() {
            return inputAttachments.clone();
        }

        public DepthMode getDepthMode() {
            return depthMode;
        }

        @Override
        public String toString() {
            return "Subpass[colors=" + Arrays.toString(colorAttachments) + ", inputs=" + Arrays.toString(inputAttachments)
                + ", depthMode=" + depthMode + "]";
        }

        /** Depth attachment behavior for a subpass. */
        public enum DepthMode {
            NONE,
            READ_WRITE,
            READ_ONLY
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
        private final int dependencyFlags;

        public Dependency(int srcSubpass, int dstSubpass, int srcStageMask, int srcAccessMask, int dstStageMask, int dstAccessMask) {
            this(srcSubpass, dstSubpass, srcStageMask, srcAccessMask, dstStageMask, dstAccessMask, 0);
        }

        public Dependency(int srcSubpass, int dstSubpass, int srcStageMask, int srcAccessMask, int dstStageMask, int dstAccessMask, int dependencyFlags) {
            if(srcStageMask == 0 || dstStageMask == 0) {
                throw new IllegalArgumentException("Dependency source and destination stage masks must not be zero");
            }
            this.srcSubpass = srcSubpass;
            this.dstSubpass = dstSubpass;
            this.srcStageMask = srcStageMask;
            this.srcAccessMask = srcAccessMask;
            this.dstStageMask = dstStageMask;
            this.dstAccessMask = dstAccessMask;
            this.dependencyFlags = dependencyFlags;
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
