package ca.artemis.game.world;

import ca.artemis.vulkan.api.memory.VulkanBuffer;

/** A placed mesh plus its LOD1 variant and all instance transforms. */
public class MeshSet {
    GpuMesh lod0;
    GpuMesh lod1;              // null when the mesh has no LOD1 variant
    GpuMesh lod2;              // octahedral impostor quad, null when none
    GpuMesh[] treeLevels;      // native tree mesh LODs (index = mesh LOD, [0] == lod0); null for non-trees
    GpuMesh[] meshLevels;      // ordinary xlmsh mesh LODs (index = descriptor LOD, [0] == lod0); null when single-level
    float meshLodScale = 1f;   // xlmsh LoDScale factor used by projected-area selection
    int treeMeshCount;         // levels before the impostor card; == treeLevels.length when the tree has no card
    float[] lodFadeStart;      // crossfade start time (s), valid while lodFadeFrom >= 0
    byte[] lodFadeFrom;        // outgoing level of a running crossfade, -1 = none
    float[] lodSeen;           // last classify time (s) the instance was visible; <0 = never
    byte[] lodState;           // per instance current LOD (-1 = unset), drives selection hysteresis
    GpuMesh shadowProxy;       // very coarse mesh for the far shadow cascade, null when none
    float[] instances;         // instanceCount * 24 floats: 16 matrix + 4 metadata + world center(3) + world radius
    int instanceCount;
    byte[] drawKind;           // classify scratch: 0 invisible, otherwise span index + 1 for single-level chains
    int[] visibleIndices;      // classify scratch: compacted instances visible in the current frame
    int visibleCount;
    boolean hasOpaque;
    boolean hasBlend;
    boolean backdrop;             // low-detail world backdrop; excluded from sun-shadow caster collection
    boolean paintedVegetation;      // embedded painted vegetation; shader-invisible beyond the configured grass fade
    int graphModeBits;            // mesh-set-local shader bits ORed into each material graph mode
    int[] cellFirst;           // cell table: instances [first, first+count) are cell-contiguous
    int[] cellCount;
    float[] cellSphere;        // per cell: center xyz + radius (conservative, from AABB)
}

