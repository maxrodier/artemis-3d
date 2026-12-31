package ca.artemis.vulkan.api.pipeline;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkExtent2D;
import org.lwjgl.vulkan.VkOffset2D;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;

/**
 * Static or dynamic viewport/scissor state for graphics-pipeline creation.
 * <p>
 * Counts can be supplied explicitly or inferred from the added viewport/scissor instances. Static state requires one
 * object per effective count; dynamic state requires only positive counts.
 */
public class ViewportState {

    private int viewportCount = 0;
    private final List<Viewport> viewports = new ArrayList<>();
    private int scissorCount = 0;
    private final List<Scissor> scissors = new ArrayList<>();

    /**
     * Writes this state into LWJGL pipeline-creation memory.
     *
     * @param stack memory stack receiving the native structures
     * @return populated viewport state create-info
     */
    public VkPipelineViewportStateCreateInfo buildViewportStateCreateInfo(MemoryStack stack) {
        VkViewport.Buffer pViewports = viewports.size() == 0 ? null : VkViewport.calloc(viewports.size(), stack);
        for(int i = 0; i < viewports.size(); i++) {
            pViewports.put(i, viewports.get(i).build(stack));
        }
        VkRect2D.Buffer pScissors = scissors.size() == 0 ? null : VkRect2D.calloc(scissors.size(), stack);
        for(int i = 0; i < scissors.size(); i++) {
            pScissors.put(i, scissors.get(i).build(stack));
        }

        return VkPipelineViewportStateCreateInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
            .viewportCount(effectiveViewportCount())
            .pViewports(pViewports)
            .scissorCount(effectiveScissorCount())
            .pScissors(pScissors);
    }

    /**
     * Validates counts and static-object consistency.
     *
     * @param dynamicViewport whether the pipeline uses dynamic viewport state
     * @param dynamicScissor whether the pipeline uses dynamic scissor state
     * @throws IllegalStateException if counts are not positive or static state is inconsistent
     */
    public void validate(boolean dynamicViewport, boolean dynamicScissor) {
        if(effectiveViewportCount() <= 0) {
            throw new IllegalStateException("Pipeline viewport count must be positive");
        }
        if(effectiveScissorCount() <= 0) {
            throw new IllegalStateException("Pipeline scissor count must be positive");
        }
        if(!dynamicViewport && viewports.size() != effectiveViewportCount()) {
            throw new IllegalStateException("Static viewport state requires one viewport per viewport count");
        }
        if(!dynamicScissor && scissors.size() != effectiveScissorCount()) {
            throw new IllegalStateException("Static scissor state requires one scissor per scissor count");
        }
    }

    private int effectiveViewportCount() {
        return viewportCount > 0 ? viewportCount : viewports.size();
    }

    private int effectiveScissorCount() {
        return scissorCount > 0 ? scissorCount : scissors.size();
    }

    public ViewportState setViewportCount(int viewportCount) {
        if(viewportCount <= 0) {
            throw new IllegalArgumentException("Viewport count must be positive");
        }
        this.viewportCount = viewportCount;
        return this;
    }

    public ViewportState addViewport(Viewport viewport) {
        this.viewports.add(viewport);
        return this;
    }

    public ViewportState setScissorCount(int scissorCount) {
        if(scissorCount <= 0) {
            throw new IllegalArgumentException("Scissor count must be positive");
        }
        this.scissorCount = scissorCount;
        return this;
    }

    public ViewportState addScissors(Scissor scissor) {
        this.scissors.add(scissor);
        return this;
    }

    /**
     * Immutable viewport rectangle and depth range.
     */
    public static class Viewport {

        private final int x;
        private final int y;
        private final int width;
        private final int height;
        private final float minDepth;
        private final float maxDepth;

        /**
         * Creates a viewport.
         *
         * @param x left coordinate in pixels
         * @param y top coordinate in pixels
         * @param width positive width in pixels
         * @param height positive height in pixels
         * @param minDepth minimum depth value
         * @param maxDepth maximum depth value
         */
        public Viewport(int x, int y, int width, int height, float minDepth, float maxDepth) {
            if(width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Viewport width and height must be positive");
            }
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
            this.minDepth = minDepth;
            this.maxDepth = maxDepth;
        }

        public VkViewport build(MemoryStack stack) {
            return VkViewport.calloc(stack).set(x, y, width, height, minDepth, maxDepth);
        }
    }

    /**
     * Immutable scissor rectangle.
     */
    public static class Scissor {

        private final int x;
        private final int y;
        private final int width;
        private final int height;

        /**
         * Creates a scissor rectangle.
         *
         * @param x left coordinate in pixels
         * @param y top coordinate in pixels
         * @param width positive width in pixels
         * @param height positive height in pixels
         */
        public Scissor(int x, int y, int width, int height) {
            if(width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Scissor width and height must be positive");
            }
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        public VkRect2D build(MemoryStack stack) {
            return VkRect2D.calloc(stack).set(VkOffset2D.calloc(stack).set(x, y), VkExtent2D.calloc(stack).set(width, height));
        }
    }
}
