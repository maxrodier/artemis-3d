package ca.artemis.engine.vulkan.api.framebuffer;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkAttachmentDescription;
import org.lwjgl.vulkan.VkAttachmentReference;
import org.lwjgl.vulkan.VkRenderPassCreateInfo;
import org.lwjgl.vulkan.VkSubpassDependency;
import org.lwjgl.vulkan.VkSubpassDescription;

import ca.artemis.engine.vulkan.api.context.VulkanDevice;

public class RenderPass {

    private final long handle;

    public RenderPass(long handle) {
        this.handle = handle;
    }

    public void destroy(VulkanDevice device) {
        VK11.vkDestroyRenderPass(device.getHandle(), handle, null);
    }

    public long getHandle() {
        return handle;
    }

    public static class Builder {
        
        private List<Attachement> colorAttachments = new ArrayList<>();
        private Attachement depthAttachement;
        private final List<Subpass> subpasses = new ArrayList<>();
        private final List<Dependency> dependencies = new ArrayList<>();

        /** depthMode: 0 = no depth, 1 = depth attachment (read/write), 2 = depth read-only. */
        public Builder addSubpass(int[] colors, int[] inputs, int depthMode) {
            subpasses.add(new Subpass(colors, inputs, depthMode));
            return this;
        }

        public Builder addDependency(int src, int dst, int srcStage, int srcAccess, int dstStage, int dstAccess, boolean byRegion) {
            dependencies.add(new Dependency(src, dst, srcStage, srcAccess, dstStage, dstAccess, byRegion));
            return this;
        }

        public RenderPass build(VulkanDevice device) {
            try(MemoryStack stack = MemoryStack.stackPush()) {
                int size = depthAttachement == null ? colorAttachments.size() : colorAttachments.size() + 1;
                VkAttachmentDescription.Buffer pAttachments = VkAttachmentDescription.calloc(size, stack);
                for(int i = 0; i < colorAttachments.size(); i++) {
                    buildAttachement(pAttachments.get(i), colorAttachments.get(i));
                }
                if(depthAttachement != null)
                    buildAttachement(pAttachments.get(colorAttachments.size()), depthAttachement);

                VkAttachmentReference.Buffer pColorAttachments = colorAttachments.isEmpty() ? null : VkAttachmentReference.calloc(colorAttachments.size(), stack);
                for(int i = 0; i < colorAttachments.size(); i++) {
                    buildAttachementReference(pColorAttachments.get(i), i, VK11.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                }
                
                VkAttachmentReference pDepthAttachement = null;
                if(depthAttachement != null) {
                    pDepthAttachement = VkAttachmentReference.calloc(stack);
                    buildAttachementReference(pDepthAttachement, colorAttachments.size(), VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);    
                }

                VkSubpassDescription.Buffer pSubpasses;
                VkSubpassDependency.Buffer pDependencies;
                if (subpasses.isEmpty()) {
                    pSubpasses = VkSubpassDescription.calloc(1, stack);
                    pSubpasses.get(0)
                        .pipelineBindPoint(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS)
                        .colorAttachmentCount(colorAttachments.size())
                        .pColorAttachments(pColorAttachments)
                        .pDepthStencilAttachment(pDepthAttachement);

                    pDependencies = VkSubpassDependency.calloc(1, stack)
                        .srcSubpass(VK11.VK_SUBPASS_EXTERNAL)
                        .dstSubpass(0)
                        .srcStageMask(VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK11.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT)
                        .srcAccessMask(VK11.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                        .dstStageMask(VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK11.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK11.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT)
                        .dstAccessMask(VK11.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK11.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
                } else {
                    int depthIndex = colorAttachments.size();
                    pSubpasses = VkSubpassDescription.calloc(subpasses.size(), stack);
                    for (int i = 0; i < subpasses.size(); i++) {
                        Subpass sp = subpasses.get(i);
                        VkAttachmentReference.Buffer colors = sp.colors.length == 0 ? null : VkAttachmentReference.calloc(sp.colors.length, stack);
                        for (int c = 0; c < sp.colors.length; c++) buildAttachementReference(colors.get(c), sp.colors[c], VK11.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                        VkAttachmentReference.Buffer inputs = sp.inputs.length == 0 ? null : VkAttachmentReference.calloc(sp.inputs.length, stack);
                        for (int c = 0; c < sp.inputs.length; c++) {
                            boolean isDepth = sp.inputs[c] == depthIndex;
                            buildAttachementReference(inputs.get(c), sp.inputs[c],
                                isDepth ? VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL : VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                        }
                        VkAttachmentReference depthRef = null;
                        if (sp.depthMode != 0) {
                            depthRef = VkAttachmentReference.calloc(stack);
                            buildAttachementReference(depthRef, depthIndex, sp.depthMode == 1
                                ? VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL : VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL);
                        }
                        VkSubpassDescription d = pSubpasses.get(i)
                            .pipelineBindPoint(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS)
                            .pDepthStencilAttachment(depthRef);
                        if (colors != null) d.colorAttachmentCount(sp.colors.length).pColorAttachments(colors);
                        if (inputs != null) d.pInputAttachments(inputs);
                    }
                    pDependencies = VkSubpassDependency.calloc(dependencies.size(), stack);
                    for (int i = 0; i < dependencies.size(); i++) {
                        Dependency dep = dependencies.get(i);
                        pDependencies.get(i)
                            .srcSubpass(dep.src).dstSubpass(dep.dst)
                            .srcStageMask(dep.srcStage).srcAccessMask(dep.srcAccess)
                            .dstStageMask(dep.dstStage).dstAccessMask(dep.dstAccess)
                            .dependencyFlags(dep.byRegion ? VK11.VK_DEPENDENCY_BY_REGION_BIT : 0);
                    }
                }

                VkRenderPassCreateInfo pCreateInfo = VkRenderPassCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(pAttachments)
                    .pSubpasses(pSubpasses)
                    .pDependencies(pDependencies);

                LongBuffer pRenderPass = stack.callocLong(1);
                if(VK11.vkCreateRenderPass(device.getHandle(), pCreateInfo, null, pRenderPass) != VK11.VK_SUCCESS) {
                    throw new AssertionError("Failed to create render pass!");
                }
                return new RenderPass(pRenderPass.get(0));
            }
        }

        private void buildAttachement(VkAttachmentDescription description, Attachement attachement) {
            description
                .format(attachement.getFormat())
                .samples(attachement.getSamples())
                .loadOp(attachement.getLoadOp())
                .storeOp(attachement.getStoreOp())
                .stencilLoadOp(attachement.getStencilLoadOp())
                .stencilStoreOp(attachement.getStencilStoreOp())
                .initialLayout(attachement.getInitialLayout())
                .finalLayout(attachement.getFinalLayout());
        }

        private void buildAttachementReference(VkAttachmentReference reference, int index, int layout) {
            reference
                .attachment(index)
                .layout(layout);
        }

        public Builder addColorAttachment(Attachement attachement) {
            colorAttachments.add(attachement);
            return this;
        }

        public Builder setDepthAttachment(Attachement attachement) {
            depthAttachement = attachement;
            return this;
        }
    }

    
    private static final class Subpass {
        final int[] colors, inputs;
        final int depthMode;
        Subpass(int[] colors, int[] inputs, int depthMode) { this.colors = colors; this.inputs = inputs; this.depthMode = depthMode; }
    }

    private static final class Dependency {
        final int src, dst, srcStage, srcAccess, dstStage, dstAccess;
        final boolean byRegion;
        Dependency(int src, int dst, int srcStage, int srcAccess, int dstStage, int dstAccess, boolean byRegion) {
            this.src = src; this.dst = dst; this.srcStage = srcStage; this.srcAccess = srcAccess;
            this.dstStage = dstStage; this.dstAccess = dstAccess; this.byRegion = byRegion;
        }
    }

    public static class Attachement {

        private int format;
        private int samples;
        private int loadOp;
        private int storeOp;
        private int stencilLoadOp;
        private int stencilStoreOp;
        private int initialLayout;
        private int finalLayout;

        public Attachement setFormat(int format) {
            this.format = format;
            return this;
        }

        private int getFormat() {
            return format;
        }

        public Attachement setSamples(int samples) {
            this.samples = samples;
            return this;
        }

        private int getSamples() {
            return samples;
        }

        public Attachement setLoadOp(int loadOp) {
            this.loadOp = loadOp;
            return this;
        }

        private int getLoadOp() {
            return loadOp;
        }

        public Attachement setStoreOp(int storeOp) {
            this.storeOp = storeOp;
            return this;
        }

        private int getStoreOp() {
            return storeOp;
        }

        public Attachement setStencilLoadOp(int stencilLoadOp) {
            this.stencilLoadOp = stencilLoadOp;
            return this;
        }

        private int getStencilLoadOp() {
            return stencilLoadOp;
        }

        public Attachement setStencilStoreOp(int stencilStoreOp) {
            this.stencilStoreOp = stencilStoreOp;
            return this;
        }

        private int getStencilStoreOp() {
            return stencilStoreOp;
        }

        public Attachement setInitialLayout(int initialLayout) {
            this.initialLayout = initialLayout;
            return this;
        }

        private int getInitialLayout() {
            return initialLayout;
        }

        public Attachement setFinalLayout(int finalLayout) {
            this.finalLayout = finalLayout;
            return this;
        }

        private int getFinalLayout() {
            return finalLayout;
        }
    }
}