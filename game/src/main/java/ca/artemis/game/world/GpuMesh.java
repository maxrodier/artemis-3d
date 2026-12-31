package ca.artemis.game.world;

import ca.artemis.engine.vulkan.api.memory.VulkanBuffer;

/** Static mesh geometry (vertex/index buffers + material ranges). */
public class GpuMesh {
    VulkanBuffer vertexBuffer;
    VulkanBuffer indexBuffer;
    int[] rangeFirst;
    int[] rangeCount;
    int[] rangeMaterial;       // index into materials list, resolved after texture upload
    String[] rangeMaterialName;
    float[] boundsCenter;      // bounding sphere center in local mesh units (3 floats)
    float boundsRadius;        // bounding sphere radius in local mesh units
}

