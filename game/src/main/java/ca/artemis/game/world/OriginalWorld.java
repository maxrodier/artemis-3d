package ca.artemis.game.world;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueue;

import ca.artemis.engine.render.scene.InstanceStreamStats;
import ca.artemis.engine.render.scene.RecordStats;
import ca.artemis.engine.render.scene.RenderTexture;
import ca.artemis.engine.render.scene.RenderWorld;
import ca.artemis.vulkan.api.commands.SecondaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.context.VulkanPhysicalDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.engine.render.vulkan.ShaderProgram;

/** RenderWorld backed directly by the original Gothic 3 archive formats. */
public class OriginalWorld implements RenderWorld {

    private final VulkanDevice device;
    private final VulkanMemoryAllocator allocator;
    private final GpuUploader uploader;
    private final WorldTextures textures;
    private final WorldMaterials mats = new WorldMaterials();
    private final WorldRenderer renderer;
    private final OriginalWorldLoader loader;
    public final List<MeshSet> meshSets = new ArrayList<>();
    public final List<Material> materials = mats.materials;
    public final Map<String, Integer> materialIndex = mats.materialIndex;
    public VulkanSampler sampler;
    private int totalInstances;
    public float centerX, centerY, centerZ;
    public float worldSize = 1000f;

    private OriginalWorld(VulkanDevice device, VulkanMemoryAllocator allocator, VkQueue queue, VulkanPhysicalDevice phys) {
        this.device = device;
        this.allocator = allocator;
        this.uploader = new GpuUploader(device, allocator, queue, phys);
        this.textures = new WorldTextures(device, allocator, queue, uploader, mats);
        this.renderer = new WorldRenderer(allocator, meshSets, mats);
        this.loader = new OriginalWorldLoader(device, allocator, uploader, textures, mats, meshSets);
    }

    public static OriginalWorld load(VulkanDevice device, VulkanMemoryAllocator allocator, VkQueue queue, VulkanPhysicalDevice phys) {
        OriginalWorld world = new OriginalWorld(device, allocator, queue, phys);
        world.loader.load();
        world.totalInstances = world.loader.totalInstances;
        world.centerX = world.loader.centerX;
        world.centerY = world.loader.centerY;
        world.centerZ = world.loader.centerZ;
        world.worldSize = world.loader.worldSize;
        world.sampler = world.loader.sampler;
        world.renderer.allocateStreams(world.totalInstances);
        System.out.println(allocator.formatStatistics("world assets after load"));
        return world;
    }

    @Override public int getMeshSetCount() { return meshSets.size(); }
    @Override public int getMaterialCount() { return materials.size(); }
    @Override public RenderTexture getMaterial(int index) { return materials.get(index); }
    @Override public VulkanSampler getSampler() { return sampler; }
    @Override public float getCenterX() { return centerX; }
    @Override public float getCenterY() { return centerY; }
    @Override public float getCenterZ() { return centerZ; }
    @Override public float getWorldSize() { return worldSize; }
    @Override public float[] getLocalLightData() { return loader.localLightData(); }
    @Override public RenderTexture getBackdropCoverageTexture() { return loader.backdropCoverageTexture(); }

    @Override
    public Material uploadRawTexture(String name, int width, int height, int vkFormat, ByteBuffer data) {
        return textures.uploadRawTexture(name, width, height, vkFormat, data);
    }

    @Override
    public void classify(float[] view, float tanHalfFovY, float aspect, float zNear, float zFar,
            float camX, float camY, float camZ, int frameIndex) {
        renderer.classify(view, tanHalfFovY, aspect, zNear, zFar, camX, camY, camZ, frameIndex);
    }

    @Override
    public InstanceStreamStats getVisibleInstanceStreamStats() {
        return renderer.visibleStreamStats();
    }

    @Override
    public int getShadowInstanceStreamCount() {
        return WorldRenderer.SHADOW_CASCADES;
    }

    @Override
    public InstanceStreamStats getShadowInstanceStreamStats(int cascade) {
        return renderer.shadowStreamStats(cascade);
    }

    @Override
    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer commandBuffer, ShaderProgram shaderProgram,
            DescriptorSet[] frameSets, int frameIndex, float time, int passMask) {
        return renderer.record(stack, commandBuffer, shaderProgram, frameSets, frameIndex, time, passMask);
    }

    @Override
    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer commandBuffer, ShaderProgram shaderProgram,
            DescriptorSet[] frameSets, int frameIndex, float time, int passMask, int meshBegin, int meshEnd, int meshStride) {
        return renderer.record(stack, commandBuffer, shaderProgram, frameSets, frameIndex, time, passMask, meshBegin, meshEnd, meshStride);
    }

    @Override
    public void classifyShadow(int frame, int cascade, float[] lightView, float halfExtent, float nearDepth, float farDepth,
            float minRadius, float camX, float camY, float camZ) {
        renderer.classifyShadow(frame, cascade, lightView, halfExtent, nearDepth, farDepth, minRadius, camX, camY, camZ);
    }

    @Override
    public void recordShadow(MemoryStack stack, VkCommandBuffer commandBuffer, GraphicsPipeline pipeline,
            DescriptorSet[] frameSets, int frame, int cascade, float[] lightViewProjection) {
        renderer.recordShadow(stack, commandBuffer, pipeline, frameSets, frame, cascade, lightViewProjection);
    }

    @Override
    public void close() throws Exception {
        for (MeshSet meshSet : meshSets) {
            destroyGeometry(meshSet.lod0);
            if (meshSet.treeLevels != null) for (int l = 1; l < meshSet.treeLevels.length; l++) destroyGeometry(meshSet.treeLevels[l]);
            if (meshSet.meshLevels != null) for (int l = 1; l < meshSet.meshLevels.length; l++) destroyGeometry(meshSet.meshLevels[l]);
            if (meshSet.lod1 != null) destroyGeometry(meshSet.lod1);
            if (meshSet.lod2 != null) destroyGeometry(meshSet.lod2);
            if (meshSet.shadowProxy != null) destroyGeometry(meshSet.shadowProxy);
        }
        for (Material material : materials) {
            material.view.close();
            material.image.close();
            if (material.view2 != null) { material.view2.close(); material.image2.close(); }
            if (material.view3 != null) { material.view3.close(); material.image3.close(); }
            if (material.view4 != null) { material.view4.close(); material.image4.close(); }
        }
        for (Material material : mats.extraTextures) {
            material.view.close();
            material.image.close();
        }
        if (sampler != null) sampler.close();
        renderer.close();
        uploader.close();
    }

    private void destroyGeometry(GpuMesh mesh) {
        if (mesh == null) return;
        mesh.vertexBuffer.close();
        mesh.indexBuffer.close();
    }
}
