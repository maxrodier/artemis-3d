package ca.artemis.game.world;

import ca.artemis.engine.vulkan.api.memory.VulkanBuffer;

/** A placed mesh plus its LOD1 variant and all instance transforms. */
public class MeshSet {
    GpuMesh lod0;
    GpuMesh lod1;              // null when the mesh has no LOD1 variant
    GpuMesh lod2;              // octahedral impostor quad, null when none
    GpuMesh[] treeLevels;      // native tree mesh LODs (index = mesh LOD, [0] == lod0); null for non-trees
    int treeMeshCount;         // levels before the impostor card; == treeLevels.length when the tree has no card
    float[] treeFadeStart;     // crossfade start time (s), valid while treeFadeFrom >= 0
    byte[] treeFadeFrom;       // outgoing level of a running crossfade, -1 = none
    float[] treeSeen;          // last classify time (s) the instance was visible; <0 = never
    byte[] treeState;          // per instance current tree LOD (-1 = unset), drives selection hysteresis
    GpuMesh shadowProxy;       // very coarse mesh for the far shadow cascade, null when none
    float[] instances;         // instanceCount * 20 floats: 16 matrix + world center(3) + world radius
    int instanceCount;
    boolean hasOpaque;
    boolean hasBlend;
    int[] cellFirst;           // cell table: instances [first, first+count) are cell-contiguous
    int[] cellCount;
    float[] cellSphere;        // per cell: center xyz + radius (conservative, from AABB)
}

