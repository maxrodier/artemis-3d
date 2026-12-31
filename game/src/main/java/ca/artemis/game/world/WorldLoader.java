package ca.artemis.game.world;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import static ca.artemis.game.world.GpuUploader.bulkCopy;
import static ca.artemis.game.world.GpuUploader.mapReadOnly;
import static ca.artemis.game.world.GpuUploader.readUtf;
import static ca.artemis.game.world.GpuUploader.toByteBuffer;

import ca.artemis.engine.render.RenderConfig;
import ca.artemis.engine.vulkan.api.context.VulkanDevice;
import ca.artemis.engine.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.engine.vulkan.api.memory.VulkanBuffer;
import ca.artemis.engine.vulkan.api.memory.VulkanSampler;

/**
 * World loading: the cooked binary fast path (meshes.cmesh / instances.cinst /
 * materials.cmat written by tools-cook) with the legacy OBJ+JSON manifest path
 * as fallback. Fills the shared mesh-set list and material tables; outputs
 * instance count, world bounds and the sampler for the facade to pick up.
 * Geometry uploads batch through the shared {@link GpuUploader}.
 */
public class WorldLoader {

    private final VulkanDevice device;
    private final VulkanMemoryAllocator allocator;
    private final GpuUploader uploader;
    private final WorldTextures textures;
    private final WorldMaterials mats;
    private final List<MeshSet> meshSets;

    // outputs, picked up by GpuWorld after load()
    public float centerX, centerY, centerZ;
    public float worldSize = 1000f;
    public int totalInstances;
    public VulkanSampler sampler;

    public WorldLoader(VulkanDevice device, VulkanMemoryAllocator allocator, GpuUploader uploader, WorldTextures textures,
                       WorldMaterials mats, List<MeshSet> meshSets) {
        this.device = device;
        this.allocator = allocator;
        this.uploader = uploader;
        this.textures = textures;
        this.mats = mats;
        this.meshSets = meshSets;
    }

    public void load() {
        if (!tryLoadCooked()) {
            legacyLoad();
        }
    }

    private void legacyLoad() {
        System.out.println("[world] parsing entities...");
        Map<String, List<float[]>> instancesByMesh = parseEntities();
        System.out.println("[world] unique meshes referenced: " + instancesByMesh.size());

        Map<String, Path> objByStem = indexObjs();
        Map<String, String> matToTexture = loadTextureMap();
        Map<String, float[]> matBlend = loadBlendModes();
        sampler = new VulkanSampler.Builder().setMaxLod(32).build(device);

        java.util.Set<String> matNames = new java.util.HashSet<>();

        // pass 1: parse + upload geometry per mesh set, keep instance data on CPU
        int done = 0, withLod = 0;
        for (Map.Entry<String, List<float[]>> e : instancesByMesh.entrySet()) {
            String stem = e.getKey();
            Path obj = objByStem.get(stem);
            if (obj == null) continue;
            try {
                ObjMesh m0 = ObjMesh.load(obj);
                MeshSet ms = new MeshSet();
                ms.lod0 = uploadGeometry(m0);
                for (String mn : ms.lod0.rangeMaterialName) matNames.add(mn);

                Path lod1Obj = objByStem.get(stem + "_LOD1");
                if (lod1Obj != null) {
                    ObjMesh m1 = ObjMesh.load(lod1Obj);
                    ms.lod1 = uploadGeometry(m1);
                    for (String mn : ms.lod1.rangeMaterialName) matNames.add(mn);
                    withLod++;
                }

                ms.instanceCount = e.getValue().size();
                ms.instances = buildInstanceData(e.getValue(), ms.lod0);
                totalInstances += ms.instanceCount;
                meshSets.add(ms);
            } catch (IOException ex) {
                System.out.println("[world] OBJ load failed " + stem + ": " + ex);
            }
            if (++done % 200 == 0) {
                System.out.println("[world] meshes " + done + "/" + instancesByMesh.size() + " (lod1=" + withLod + ")");
                uploader.flushUploads();
            }
        }
        uploader.flushUploads();
        // per-pass presence flags: most meshsets have no blend materials at all,
        // lets the record loop skip them entirely instead of scanning ranges twice
System.out.println("[world] geometry done: meshSets=" + meshSets.size() + " lod1=" + withLod
            + " instances=" + totalInstances + " materials=" + matNames.size());

        // pass 2: textures
        textures.uploadTextures(matNames, matToTexture, matBlend, GpuWorld.TEXTURES_DIR, GpuWorld.COOKED_DIR);

        // pass 3: resolve material names -> indices
        for (MeshSet ms : meshSets) {
            resolveMaterials(ms.lod0);
            if (ms.lod1 != null) resolveMaterials(ms.lod1);
        }
        // per-pass presence flags: most meshsets have no blend materials at all,
        // lets the record loop skip them entirely instead of scanning ranges twice
        for (MeshSet ms : meshSets) {
            for (GpuMesh g : new GpuMesh[]{ms.lod0, ms.lod1}) {
                if (g == null) continue;
                for (int r = 0; r < g.rangeFirst.length; r++) {
                    if (mats.materials.get(g.rangeMaterial[r]).blend || (RenderConfig.DEFERRED && g.rangeMaterial[r] == mats.waterMaterialIndex)) ms.hasBlend = true;
                    else ms.hasOpaque = true;
                }
            }
        }

        // pass 4: allocate per-frame instance streams
        

        System.out.println("[world] done: materials=" + mats.materials.size());
    }

    private boolean tryLoadCooked() {
        if (!cookedFilesExist()) {
            System.out.println("[world] no cooked assets in " + GpuWorld.COOKED_DIR + " - legacy loading");
            return false;
        }
        long t0 = System.nanoTime();
        System.out.println("[world] loading cooked assets...");
        try {
            sampler = new VulkanSampler.Builder().setMaxLod(32).build(device);

            // materials lookup tables (same semantics as the TSV-derived maps)
            Map<String, String> matToTexture = new HashMap<>();
            Map<String, float[]> matBlend = new HashMap<>();
            readCookedMaterials(matToTexture, matBlend);

            // pass 1: all meshes, sequential read of the memory-mapped cmesh
            java.nio.MappedByteBuffer cmesh = mapReadOnly(Path.of(GpuWorld.COOKED_DIR, "meshes.cmesh"));
            if (cmesh.getInt() != 0x434D4D33) throw new RuntimeException("bad cmesh magic (recook with current tools-cook)");
            int meshCount = cmesh.getInt();
            List<GpuMesh> meshes = new ArrayList<>(meshCount);
            List<String> meshStems = new ArrayList<>(meshCount);
            for (int i = 0; i < meshCount; i++) {
                meshStems.add(readUtf(cmesh));
                GpuMesh g = new GpuMesh();
                int vertexCount = cmesh.getInt();
                int indexCount = cmesh.getInt();
                g.boundsCenter = new float[]{cmesh.getFloat(), cmesh.getFloat(), cmesh.getFloat()};
                g.boundsRadius = cmesh.getFloat();
                int rangeCount = cmesh.getInt();
                g.rangeFirst = new int[rangeCount];
                g.rangeCount = new int[rangeCount];
                g.rangeMaterialName = new String[rangeCount];
                g.rangeMaterial = new int[rangeCount];
                for (int r = 0; r < rangeCount; r++) {
                    g.rangeMaterialName[r] = readUtf(cmesh);
                    g.rangeFirst[r] = cmesh.getInt();
                    g.rangeCount[r] = cmesh.getInt();
                }

                int vbytes = vertexCount * 12 * 4;
                ByteBuffer vdata = MemoryUtil.memAlloc(vbytes);
                bulkCopy(cmesh, vdata, vbytes);
                g.vertexBuffer = new VulkanBuffer.Builder()
                    .setLength(vertexCount).setSize(48)
                    .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .setMemoryUsage(Vma.VMA_MEMORY_USAGE_GPU_ONLY)
                    .build(allocator);
                uploader.queueUpload(g.vertexBuffer, vdata);

                int ibytes = indexCount * 4;
                ByteBuffer idata = MemoryUtil.memAlloc(ibytes);
                bulkCopy(cmesh, idata, ibytes);
                g.indexBuffer = new VulkanBuffer.Builder()
                    .setLength(indexCount).setSize(4)
                    .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .setMemoryUsage(Vma.VMA_MEMORY_USAGE_GPU_ONLY)
                    .build(allocator);
                uploader.queueUpload(g.indexBuffer, idata);

                // tangent stream (vec4/vertex) is cooked for phase 2; legacy forward renderer ignores it
                cmesh.position(cmesh.position() + vertexCount * 16);

                meshes.add(g);
                if ((i + 1) % 500 == 0) {
                    System.out.println("[world] cooked meshes " + (i + 1) + "/" + meshCount);
                    uploader.flushUploads();
                }
            }
            uploader.flushUploads();

            // pass 2: instances
            java.nio.MappedByteBuffer cinst = mapReadOnly(Path.of(GpuWorld.COOKED_DIR, "instances.cinst"));
            if (cinst.getInt() != 0x43494E35) throw new RuntimeException("bad cinst magic");
            int meshSetCount = cinst.getInt();
            float minX=Float.MAX_VALUE, minY=Float.MAX_VALUE, minZ=Float.MAX_VALUE;
            float maxX=-Float.MAX_VALUE, maxY=-Float.MAX_VALUE, maxZ=-Float.MAX_VALUE;
            java.util.Set<String> matNames = new java.util.HashSet<>();
            for (int ms = 0; ms < meshSetCount; ms++) {
                String stem = readUtf(cinst); // mesh linkage is by index
                boolean skipMeshSet = !GpuWorld.SHOW_WORLD_BORDER && stem.startsWith("G3_World_Border");
                int lod0Index = cinst.getInt();
                int lod1Index = cinst.getInt();
                int lod2Index = cinst.getInt();
                int shadowIndex = cinst.getInt();
                int instanceCount = cinst.getInt();
                MeshSet meshSet = new MeshSet();
                meshSet.lod0 = meshes.get(lod0Index);
                meshSet.lod1 = lod1Index >= 0 ? meshes.get(lod1Index) : null;
                meshSet.lod2 = lod2Index >= 0 ? meshes.get(lod2Index) : null;
                meshSet.shadowProxy = shadowIndex >= 0 ? meshes.get(shadowIndex) : null;
                meshSet.instanceCount = instanceCount;

                int cellN = cinst.getInt();
                meshSet.cellFirst = new int[cellN];
                meshSet.cellCount = new int[cellN];
                meshSet.cellSphere = new float[cellN * 4];
                for (int c = 0; c < cellN; c++) {
                    meshSet.cellFirst[c] = cinst.getInt();
                    meshSet.cellCount[c] = cinst.getInt();
                    float x0 = cinst.getFloat(), y0 = cinst.getFloat(), z0 = cinst.getFloat();
                    float x1 = cinst.getFloat(), y1 = cinst.getFloat(), z1 = cinst.getFloat();
                    float hx = (x1 - x0) / 2, hy = (y1 - y0) / 2, hz = (z1 - z0) / 2;
                    meshSet.cellSphere[c*4] = x0 + hx; meshSet.cellSphere[c*4+1] = y0 + hy;
                    meshSet.cellSphere[c*4+2] = z0 + hz;
                    meshSet.cellSphere[c*4+3] = (float) Math.sqrt(hx*hx + hy*hy + hz*hz);
                }

                float[] data = new float[instanceCount * 20];
                GpuMesh lod0 = meshSet.lod0;
                float cx = lod0.boundsCenter[0], cy = lod0.boundsCenter[1], cz = lod0.boundsCenter[2];
                float radius = lod0.boundsRadius;
                for (int inst = 0; inst < instanceCount; inst++) {
                    int d = inst * 20;
                    for (int k = 0; k < 16; k++) data[d + k] = cinst.getFloat();
                    data[d+16] = data[d+0]*cx + data[d+4]*cy + data[d+8]*cz  + data[d+12];
                    data[d+17] = data[d+1]*cx + data[d+5]*cy + data[d+9]*cz  + data[d+13];
                    data[d+18] = data[d+2]*cx + data[d+6]*cy + data[d+10]*cz + data[d+14];
                    float sx = data[d+0]*data[d+0] + data[d+1]*data[d+1] + data[d+2]*data[d+2];
                    float sy = data[d+4]*data[d+4] + data[d+5]*data[d+5] + data[d+6]*data[d+6];
                    float sz = data[d+8]*data[d+8] + data[d+9]*data[d+9] + data[d+10]*data[d+10];
                    data[d+19] = radius * (float) Math.sqrt(Math.max(sx, Math.max(sy, sz)));
                    minX=Math.min(minX,data[d+12]); maxX=Math.max(maxX,data[d+12]);
                    minY=Math.min(minY,data[d+13]); maxY=Math.max(maxY,data[d+13]);
                    minZ=Math.min(minZ,data[d+14]); maxZ=Math.max(maxZ,data[d+14]);
                }
                meshSet.instances = data;
                meshSet.instanceCount = instanceCount;
                if (!skipMeshSet) {
                    totalInstances += instanceCount;
                    meshSets.add(meshSet);
                    for (String mn : meshSet.lod0.rangeMaterialName) matNames.add(mn);
                    if (meshSet.lod1 != null) for (String mn : meshSet.lod1.rangeMaterialName) matNames.add(mn);
                    if (meshSet.lod2 != null) for (String mn : meshSet.lod2.rangeMaterialName) matNames.add(mn);
                    if (meshSet.shadowProxy != null) for (String mn : meshSet.shadowProxy.rangeMaterialName) matNames.add(mn);
                }
            }
            centerX = (minX+maxX)/2; centerY=(minY+maxY)/2; centerZ=(minZ+maxZ)/2;
            worldSize = Math.max(maxX-minX, Math.max(maxY-minY, maxZ-minZ));
            System.out.println("[world] cooked geometry done: meshSets=" + meshSets.size()
                + " instances=" + totalInstances + " bounds size=" + worldSize);

            // pass 3: textures (same path as legacy)
            textures.uploadTextures(matNames, matToTexture, matBlend, GpuWorld.TEXTURES_DIR, GpuWorld.COOKED_DIR);

            // pass 4: resolve material names -> indices
            for (MeshSet ms : meshSets) {
                resolveMaterials(ms.lod0);
                if (ms.lod1 != null) resolveMaterials(ms.lod1);
                if (ms.lod2 != null) resolveMaterials(ms.lod2);
                if (ms.shadowProxy != null) resolveMaterials(ms.shadowProxy);
            }
            for (MeshSet ms : meshSets) {
                for (GpuMesh g : new GpuMesh[]{ms.lod0, ms.lod1, ms.lod2}) {
                    if (g == null) continue;
                    for (int r = 0; r < g.rangeFirst.length; r++) {
                        if (mats.materials.get(g.rangeMaterial[r]).blend || (RenderConfig.DEFERRED && g.rangeMaterial[r] == mats.waterMaterialIndex)) ms.hasBlend = true;
                        else ms.hasOpaque = true;
                    }
                }
            }

            

            System.out.println("[world] cooked load done in " + (System.nanoTime() - t0) / 1_000_000_000.0
                + "s: materials=" + mats.materials.size());
            return true;
        } catch (Exception e) {
            System.out.println("[world] cooked load FAILED, falling back to legacy: " + e);
            e.printStackTrace();
            return false;
        }
    }

    private boolean cookedFilesExist() {
        return Files.exists(Path.of(GpuWorld.COOKED_DIR, "meshes.cmesh"))
            && Files.exists(Path.of(GpuWorld.COOKED_DIR, "instances.cinst"))
            && Files.exists(Path.of(GpuWorld.COOKED_DIR, "materials.cmat"));
    }
    private void readCookedMaterials(Map<String, String> matToTexture, Map<String, float[]> matBlend) throws IOException {
        java.nio.MappedByteBuffer cmat = mapReadOnly(Path.of(GpuWorld.COOKED_DIR, "materials.cmat"));
        if (cmat.getInt() != 0x434D5432) throw new RuntimeException("bad cmat magic");
        int count = cmat.getInt();
        for (int i = 0; i < count; i++) {
            String name = readUtf(cmat);
            String texture = readUtf(cmat);
            float blendMode = cmat.getFloat();
            float maskRef = cmat.getFloat();
            if (!texture.isEmpty()) matToTexture.put(name, texture);
            matBlend.put(name, new float[]{blendMode, maskRef});
        }
    }
    private Map<String, List<float[]>> parseEntities() {
        Map<String, List<float[]>> map = new HashMap<>();
        float minX=Float.MAX_VALUE, minY=Float.MAX_VALUE, minZ=Float.MAX_VALUE;
        float maxX=-Float.MAX_VALUE, maxY=-Float.MAX_VALUE, maxZ=-Float.MAX_VALUE;
        try {
          for (String manifest : new String[]{GpuWorld.ENTITIES_JSON, GpuWorld.ROOT + "/manifests/veg_entities.json", GpuWorld.ROOT + "/manifests/tree_entities.json"}) {
            if (!Files.exists(Path.of(manifest))) continue;
            InputStream in = Files.newInputStream(Path.of(manifest));
            JsonArray arr = JsonParser.parseReader(new java.io.InputStreamReader(in)).getAsJsonArray();
            for (JsonElement el : arr) {
                JsonObject o = el.getAsJsonObject();
                if (!o.has("mesh") || o.get("mesh").isJsonNull()) continue;
                if (o.has("rendering") && !o.get("rendering").getAsBoolean()) continue;
                String mesh = o.get("mesh").getAsString();
                // depth meshes are invisible helper geometry: the original engine renders
                // them into a depth buffer for shore fading/absorption (smpDepthMap in
                // ge_river), never as visible surfaces
                if (mesh.toLowerCase(java.util.Locale.ROOT).contains("_depth")) continue;
                String stem = Path.of(mesh).getFileName().toString().replaceFirst("\\.[^.]+$", "");
                if (!GpuWorld.SHOW_WORLD_BORDER && stem.startsWith("G3_World_Border")) continue;
                float[] m12 = null;
                if (o.has("matrix") && !o.get("matrix").isJsonNull()) {
                    JsonArray ma = o.getAsJsonArray("matrix");
                    m12 = new float[12];
                    for (int i = 0; i < 12; i++) m12[i] = ma.get(i).getAsFloat();
                }
                float[] im = G3Transforms.instanceMatrix(m12);
                minX=Math.min(minX,im[12]); maxX=Math.max(maxX,im[12]);
                minY=Math.min(minY,im[13]); maxY=Math.max(maxY,im[13]);
                minZ=Math.min(minZ,im[14]); maxZ=Math.max(maxZ,im[14]);
                map.computeIfAbsent(stem, k -> new ArrayList<>()).add(im);
            }
          }
        } catch (Exception e) {
            throw new RuntimeException("failed to parse entities json", e);
        }
        centerX = (minX+maxX)/2; centerY=(minY+maxY)/2; centerZ=(minZ+maxZ)/2;
        worldSize = Math.max(maxX-minX, Math.max(maxY-minY, maxZ-minZ));
        System.out.println("[world] bounds center=("+centerX+","+centerY+","+centerZ+") size="+worldSize);
        return map;
    }
    private Map<String, Path> indexObjs() {
        Map<String, Path> map = new HashMap<>();
        try (var stream = Files.walk(Path.of(GpuWorld.MESHES_DIR))) {
            stream.filter(p -> p.toString().endsWith(".obj")).forEach(p -> {
                String stem = p.getFileName().toString().replaceFirst("\\.obj$", "");
                map.putIfAbsent(stem, p);
            });
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return map;
    }
    private Map<String, float[]> loadBlendModes() {
        Map<String, float[]> map = new HashMap<>();
        try {
            for (String line : Files.readAllLines(Path.of(GpuWorld.ROOT + "/manifests/material_blendmodes.tsv"))) {
                String[] t = line.split("\t");
                if (t.length >= 3) {
                    map.put(t[0], new float[]{Float.parseFloat(t[1]), Float.parseFloat(t[2])});
                }
            }
        } catch (IOException e) {
            System.out.println("[world] blendmode map missing: " + e);
        }
        return map;
    }
    private Map<String, String> loadTextureMap() {
        Map<String, String> map = new HashMap<>();
        try {
            for (String line : Files.readAllLines(Path.of(GpuWorld.TEXTURE_MAP))) {
                String[] t = line.split("\t");
                if (t.length >= 4 && t[3].equals("ok") && !t[1].isEmpty()) {
                    map.put(t[0], t[1]);
                }
            }
        } catch (IOException e) {
            System.out.println("[world] texture map missing: " + e);
        }
        return map;
    }
    /** Upload one OBJ as GPU geometry; vertex/index data is queued for batched copy. */
    private GpuMesh uploadGeometry(ObjMesh m) {
        GpuMesh g = new GpuMesh();

        g.vertexBuffer = new VulkanBuffer.Builder()
            .setLength(m.vertices.length / 12).setSize(48)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryUsage(Vma.VMA_MEMORY_USAGE_GPU_ONLY)
            .build(allocator);
        uploader.queueUpload(g.vertexBuffer, toByteBuffer(m.vertices));

        g.indexBuffer = new VulkanBuffer.Builder()
            .setLength(m.indices.length).setSize(4)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryUsage(Vma.VMA_MEMORY_USAGE_GPU_ONLY)
            .build(allocator);
        uploader.queueUpload(g.indexBuffer, toByteBuffer(m.indices));

        g.rangeFirst = new int[m.ranges.length];
        g.rangeCount = new int[m.ranges.length];
        g.rangeMaterialName = new String[m.ranges.length];
        g.rangeMaterial = new int[m.ranges.length];
        for (int i = 0; i < m.ranges.length; i++) {
            ObjMesh.MaterialRange r = m.ranges[i];
            g.rangeFirst[i] = r.firstIndex;
            g.rangeCount[i] = r.indexCount;
            g.rangeMaterialName[i] = r.material;
        }
        computeBounds(m, g);
        return g;
    }
    private static void computeBounds(ObjMesh m, GpuMesh g) {
        float minX=Float.MAX_VALUE, minY=Float.MAX_VALUE, minZ=Float.MAX_VALUE;
        float maxX=-Float.MAX_VALUE, maxY=-Float.MAX_VALUE, maxZ=-Float.MAX_VALUE;
        for (int i = 0; i < m.vertices.length; i += 12) {
            minX=Math.min(minX,m.vertices[i]);   maxX=Math.max(maxX,m.vertices[i]);
            minY=Math.min(minY,m.vertices[i+1]); maxY=Math.max(maxY,m.vertices[i+1]);
            minZ=Math.min(minZ,m.vertices[i+2]); maxZ=Math.max(maxZ,m.vertices[i+2]);
        }
        g.boundsCenter = new float[]{(minX+maxX)/2, (minY+maxY)/2, (minZ+maxZ)/2};
        float dx=maxX-minX, dy=maxY-minY, dz=maxZ-minZ;
        g.boundsRadius = (float) Math.sqrt(dx*dx+dy*dy+dz*dz) / 2;
    }
    private static float[] buildInstanceData(List<float[]> matrices, GpuMesh lod0) {
        float cx = lod0.boundsCenter[0], cy = lod0.boundsCenter[1], cz = lod0.boundsCenter[2];
        float r = lod0.boundsRadius;
        float[] data = new float[matrices.size() * 20];
        for (int i = 0; i < matrices.size(); i++) {
            float[] m = matrices.get(i);
            int d = i * 20;
            System.arraycopy(m, 0, data, d, 16);
            // world center = M * localCenter (column-major matrix)
            data[d+16] = m[0]*cx + m[4]*cy + m[8]*cz  + m[12];
            data[d+17] = m[1]*cx + m[5]*cy + m[9]*cz  + m[13];
            data[d+18] = m[2]*cx + m[6]*cy + m[10]*cz + m[14];
            // conservative world radius = local radius * largest axis scale
            float sx = m[0]*m[0] + m[1]*m[1] + m[2]*m[2];
            float sy = m[4]*m[4] + m[5]*m[5] + m[6]*m[6];
            float sz = m[8]*m[8] + m[9]*m[9] + m[10]*m[10];
            data[d+19] = r * (float) Math.sqrt(Math.max(sx, Math.max(sy, sz)));
        }
        return data;
    }
    private void resolveMaterials(GpuMesh g) {
        for (int i = 0; i < g.rangeMaterialName.length; i++) {
            Integer mi = mats.materialIndex.get(g.rangeMaterialName[i]);
            g.rangeMaterial[i] = mi != null ? mi : 0;
        }
    }
}
