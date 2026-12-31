package ca.artemis.vulkan.api.pipeline;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;

/**
 * Primitive topology and primitive-restart state for graphics-pipeline creation.
 */
public class InputAssemblyState {

    private int topology = VK11.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
    private boolean primitiveRestartEnable = false;

    /**
     * Writes this state into LWJGL pipeline-creation memory.
     *
     * @param stack memory stack receiving the native structure
     * @return populated input-assembly state create-info
     */
    public VkPipelineInputAssemblyStateCreateInfo buildInputAssemblyStateCreateInfo(MemoryStack stack) {
        return VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
            .topology(topology)
            .primitiveRestartEnable(primitiveRestartEnable);
    }

    public int getTopology() {
        return topology;
    }

    public InputAssemblyState setTopology(int topology) {
        this.topology = topology;
        return this;
    }

    public InputAssemblyState setPrimitiveRestartEnable(boolean primitiveRestartEnable) {
        this.primitiveRestartEnable = primitiveRestartEnable;
        return this;
    }
}
