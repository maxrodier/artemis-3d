package ca.artemis.game.world;


import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;


import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueue;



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

/**
 * Loads the decompiled Gothic 3 high-poly world (OBJ meshes + PNG textures +
 * entity placements) and uploads it to the GPU.
 *
 * Mesh geometry is static. Instance matrices stay on the CPU; every frame
 * {@link #classify} frustum-culls them and splits them into LOD0/LOD1 streams
 * written into per-frame mapped vertex buffers, then {@link #record} draws
 * only what is visible.
 *
 * Instance stream layout per frame: LOD0 instances are written forward from
 * index 0, LOD1 instances backward from the end, so each mesh set owns one
 * contiguous span per LOD level.
 */
public class GpuWorld implements RenderWorld {

    public static final String ROOT = System.getProperty("artemis.gothic3.root",
        System.getenv().getOrDefault("ARTEMIS_GOTHIC3_ROOT", java.nio.file.Path.of(System.getProperty("user.home"), "Data", "Gothic3_Remake").toString()));
    public static final String ENTITIES_JSON = ROOT + "/manifests/hipoly_entities.json";
    public static final String MESHES_DIR = ROOT + "/decompiled/hipoly/meshes";
    public static final String TEXTURES_DIR = ROOT + "/decompiled/hipoly/textures_src";
    public static final String TEXTURE_MAP = ROOT + "/manifests/hipoly_textures.tsv";

    public static final boolean SHOW_WORLD_BORDER = Boolean.parseBoolean(System.getProperty("artemis.worldBorder", "false"));

    private final VulkanDevice device;
    private final VulkanMemoryAllocator allocator;
    private final VkQueue graphicsQueue;
    private final GpuUploader uploader;
    private final WorldTextures textures;
    private final WorldMaterials mats = new WorldMaterials();
    public final SkinnedCharacters characters;
    private final WorldRenderer renderer;
    private final WorldLoader loader;

    private int totalInstances;
    public final List<MeshSet> meshSets = new ArrayList<>();
    public final List<Material> materials = mats.materials;
    public final Map<String, Integer> materialIndex = mats.materialIndex;
    public VulkanSampler sampler;

    // camera spawn bounds (world units)
    public float centerX, centerY, centerZ;
    public float worldSize = 1000f;

    @Override
    public int getMeshSetCount() {
        return meshSets.size();
    }

    @Override
    public int getMaterialCount() {
        return materials.size();
    }

    @Override
    public RenderTexture getMaterial(int index) {
        return materials.get(index);
    }

    @Override
    public VulkanSampler getSampler() {
        return sampler;
    }

    @Override
    public float getCenterX() {
        return centerX;
    }

    @Override
    public float getCenterY() {
        return centerY;
    }

    @Override
    public float getCenterZ() {
        return centerZ;
    }

    @Override
    public float getWorldSize() {
        return worldSize;
    }

    private GpuWorld(VulkanDevice device, VulkanMemoryAllocator allocator, VkQueue queue, VulkanPhysicalDevice phys) {
        this.device = device;
        this.allocator = allocator;
        this.graphicsQueue = queue;
        this.uploader = new GpuUploader(device, allocator, queue, phys);
        this.textures = new WorldTextures(device, allocator, queue, uploader, mats);
        this.characters = new SkinnedCharacters(device, allocator, uploader, textures, mats);
        this.renderer = new WorldRenderer(allocator, meshSets, mats);
        this.renderer.characters = characters;
        this.loader = new WorldLoader(device, allocator, uploader, textures, mats, meshSets);
    }

    public static GpuWorld load(VulkanDevice device, VulkanMemoryAllocator allocator, VkQueue queue, VulkanPhysicalDevice phys) {
        GpuWorld w = new GpuWorld(device, allocator, queue, phys);
        w.loader.load();
        w.totalInstances = w.loader.totalInstances;
        w.centerX = w.loader.centerX; w.centerY = w.loader.centerY; w.centerZ = w.loader.centerZ;
        w.worldSize = w.loader.worldSize;
        w.sampler = w.loader.sampler;
        w.renderer.allocateStreams(w.totalInstances);
        w.characters.load();
        return w;
    }



    public static final String COOKED_DIR = ROOT + "/assets/cooked";

    // ---------- RenderWorld delegation to WorldRenderer ----------

    @Override
    public void classify(float[] view, float tanHalfFovY, float aspect, float zNear, float zFar,
                         float camX, float camY, float camZ, int frameIndex) {
        characters.updateAnimation(frameIndex);
        renderer.classify(view, tanHalfFovY, aspect, zNear, zFar, camX, camY, camZ, frameIndex);
    }

    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer cb, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time) {
        return renderer.record(stack, cb, shaderProgram, frameSets, frameIndex, time);
    }

    @Override
    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer cb, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, int passMask) {
        return renderer.record(stack, cb, shaderProgram, frameSets, frameIndex, time, passMask);
    }

    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer cb, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, int passMask, int meshBegin, int meshEnd) {
        return renderer.record(stack, cb, shaderProgram, frameSets, frameIndex, time, passMask, meshBegin, meshEnd);
    }

    @Override
    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer cb, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, int passMask, int meshBegin, int meshEnd, int meshStride) {
        return renderer.record(stack, cb, shaderProgram, frameSets, frameIndex, time, passMask, meshBegin, meshEnd, meshStride);
    }

    @Override
    public void classifyShadow(int frame, int cascade, float[] lv, float half, float dFar, float minRadius,
                               float camX, float camY, float camZ) {
        renderer.classifyShadow(frame, cascade, lv, half, dFar, minRadius, camX, camY, camZ);
    }

    @Override
    public void recordShadow(MemoryStack stack, VkCommandBuffer cb, GraphicsPipeline pipeline,
                             DescriptorSet[] frameSets, int frame, int cascade, float[] lightVP) {
        renderer.recordShadow(stack, cb, pipeline, frameSets, frame, cascade, lightVP);
    }

    @Override
    public Material uploadRawTexture(String name, int w, int h, int vkFormat, ByteBuffer data) {
        return textures.uploadRawTexture(name, w, h, vkFormat, data);
    }


    @Override
    public void close() throws Exception {
        for (MeshSet ms : meshSets) {
            destroyGeometry(ms.lod0);
            if (ms.treeLevels != null) for (int level = 1; level < ms.treeLevels.length; level++) destroyGeometry(ms.treeLevels[level]);
            if (ms.lod1 != null) destroyGeometry(ms.lod1);
            if (ms.lod2 != null) destroyGeometry(ms.lod2);
            if (ms.shadowProxy != null) destroyGeometry(ms.shadowProxy);
        }
        for (Material m : materials) {
            m.view.close();
            m.image.close();
            if (m.view2 != null) { m.view2.close(); m.image2.close(); }
            if (m.view3 != null) { m.view3.close(); m.image3.close(); }
            if (m.view4 != null) { m.view4.close(); m.image4.close(); }
        }
        for (Material m : mats.extraTextures) {
            m.view.close();
            m.image.close();
        }
        if (sampler != null) sampler.close();
        renderer.close();
        characters.close();
        uploader.close();
    }

    private void destroyGeometry(GpuMesh g) {
        if (g == null) return;
        g.vertexBuffer.close();
        g.indexBuffer.close();
    }

}
