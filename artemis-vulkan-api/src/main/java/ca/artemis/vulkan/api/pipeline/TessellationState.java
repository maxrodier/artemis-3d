package ca.artemis.vulkan.api.pipeline;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPipelineTessellationStateCreateInfo;

/**
 * Tessellation patch state for graphics-pipeline creation.
 */
public class TessellationState {

    private int patchControlPoints;

    /**
     * Writes this state into LWJGL pipeline-creation memory.
     *
     * @param stack memory stack receiving the native structure
     * @return populated tessellation state create-info
     */
    public VkPipelineTessellationStateCreateInfo buildTessellationStateCreateInfo(MemoryStack stack) {
        return VkPipelineTessellationStateCreateInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_PIPELINE_TESSELLATION_STATE_CREATE_INFO)
            .patchControlPoints(patchControlPoints);
    }

    /**
     * Validates state required when patch-list topology is used.
     *
     * @throws IllegalStateException if the patch-control-point count is not positive
     */
    public void validate() {
        if(patchControlPoints <= 0) {
            throw new IllegalStateException("Tessellation patch control point count must be positive");
        }
    }

    public TessellationState setPatchControlPoints(int patchControlPoints) {
        if(patchControlPoints <= 0) {
            throw new IllegalArgumentException("Patch control point count must be positive");
        }
        this.patchControlPoints = patchControlPoints;
        return this;
    }
}
