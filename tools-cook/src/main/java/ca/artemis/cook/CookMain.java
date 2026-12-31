package ca.artemis.cook;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ca.artemis.game.world.G3Transforms;
import ca.artemis.game.world.ObjMesh;

/**
 * Offline cooker: converts the runtime inputs (entity JSON manifests, OBJ meshes,
 * material/texture TSVs) into binary cooked formats loaded directly by the engine.
 *
 * Outputs into <out> (default <root>/assets/cooked):
 *   meshes.cmesh    - all mesh geometry (12 floats/vertex, same layout as legacy)
 *   instances.cinst - per-meshset instance matrices (final render-space transforms)
 *   materials.cmat  - material name -> texture base + blend mode + mask ref
 *
 * All binary data is big-endian (Java-native). Replicates the legacy GpuWorld
 * loading semantics exactly (same filters, same OBJ weld, same matrix conversion).
 */
public class CookMain {

    // NOTE: cooked formats are LITTLE-ENDIAN (native x86/GPU order): the runtime
    // bulk-copies blob data verbatim into native-order LWJGL buffers. v2 magics.
    private static final int CMESH_MAGIC = 0x434D4D33; // CMM3 (v3: + tangent stream)
    private static final int CINST_MAGIC = 0x43494E35; // CIN5 (v5: cells + lod2 impostor + shadow proxy index)
    static final float CELL_SIZE = 128f;
    static final float LOD1_RATIO = 0.12f;      // target fraction of LOD0 indices
    static final float LOD1_ERROR = 0.08f;      // max relative simplification error (fraction of mesh extent)
    static final int LOD_MIN_TRIANGLES = 200;
    static final int SHADOW_PROXY_MIN_TRIANGLES = 600;
    static final float SHADOW_PROXY_RATIO = 0.04f;
    static final int IMPOSTOR_MIN_TRIANGLES = 1000;
    /** impostor atlases written here as PNG, then BC7-encoded into cooked/textures by cookTextures */
    static final java.util.Map<String, Path> IMPOSTOR_SOURCES = new java.util.TreeMap<>();
    /** per-tree SpeedTree materials: material name -> {texture base, blendMode, maskRef} (from manifests/tree_materials.tsv) */
    static final java.util.Map<String, String[]> TREE_MATERIALS = new java.util.TreeMap<>();
    static final java.util.Map<String, String[]> TREE_TEXTURE_BY_STEM = new HashMap<>(); // stem -> {bark, composite}
    static final java.util.Map<String, String> IMPOSTOR_MATERIALS = new java.util.TreeMap<>(); // material -> texture base   // smaller meshes are not worth a LOD
    private static final int CMAT_MAGIC  = 0x434D5432; // CMT2

    /** Little-endian binary writer over an OutputStream. */
    private static class LEWriter implements java.io.Closeable {
        private final OutputStream out;
        private final byte[] tmp = new byte[8];

        LEWriter(OutputStream out) {
            this.out = out;
        }

        void writeInt(int v) throws IOException {
            tmp[0]=(byte) v; tmp[1]=(byte)(v>>>8); tmp[2]=(byte)(v>>>16); tmp[3]=(byte)(v>>>24);
            out.write(tmp, 0, 4);
        }

        void writeFloat(float v) throws IOException {
            writeInt(Float.floatToRawIntBits(v));
        }

        void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        void writeBytes(byte[] b) throws IOException {
            out.write(b);
        }

        void flush() throws IOException {
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }

    public static void main(String[] args) throws Exception {
        String root = args.length > 0 ? args[0] : System.getProperty("artemis.gothic3.root", System.getenv().getOrDefault("ARTEMIS_GOTHIC3_ROOT", java.nio.file.Path.of(System.getProperty("user.home"), "Data", "Gothic3_Remake").toString()));
        Path out = Path.of(args.length > 1 ? args[1] : root + "/assets/cooked");
        Files.createDirectories(out);

        long t0 = System.nanoTime();
        Map<String, List<float[]>> instancesByMesh = parseEntities(root);
        System.out.println("[cook] entity parse done, unique meshes: " + instancesByMesh.size());

        Map<String, Path> objByStem = indexObjs(root);
        System.out.println("[cook] obj files indexed: " + objByStem.size());

        // sorted for deterministic output
        List<String> stems = new ArrayList<>(instancesByMesh.keySet());
        stems.removeIf(stem -> stem.startsWith("G3_World_Border"));
        stems.sort(String::compareTo);

        // pass 1: meshes.cmesh + record mesh indices per meshset
        List<int[]> meshsetMeshIndices = new ArrayList<>(); // per stem: [lod0Index, lod1Index]
        loadTreeMaterials(root);
        Map<String, String> bakeTexByMat = loadTextureMapForBake(root);
        Map<String, float[]> bakeBlendByMat = loadBlendMapForBake(root);
        for (Map.Entry<String, String[]> e : TREE_MATERIALS.entrySet()) {
            bakeTexByMat.put(e.getKey(), e.getValue()[0]);
            bakeBlendByMat.put(e.getKey(), new float[]{Float.parseFloat(e.getValue()[1]), Float.parseFloat(e.getValue()[2])});
        }
        ImpostorBaker baker = new ImpostorBaker(Path.of(root + "/decompiled/hipoly/textures_src"), bakeTexByMat, bakeBlendByMat);
        Path impostorDir = out.resolve("impostor_src");
        Files.createDirectories(impostorDir);
        int bakedImpostors = 0;
        List<String> meshsetStems = new ArrayList<>();
        List<float[]> meshsetBounds = new ArrayList<>(); // lod0 [cx,cy,cz,radius]
        int meshCount = 0;
        Map<String, Integer> meshIndexByStem = new HashMap<>();

        Path cmeshPath = out.resolve("meshes.cmesh");
        // header written with placeholder count, patched at the end
        LEWriter dm;
        try (CountedOutputStream cos = new CountedOutputStream(Files.newOutputStream(cmeshPath))) {
            dm = new LEWriter(cos);
            dm.writeInt(CMESH_MAGIC);
            dm.writeInt(0); // patched

            int skipped = 0;
            int done = 0;
            int generatedLods = 0; long trisBefore = 0, trisAfter = 0; int proxyCount = 0; long proxyTris = 0;
            for (String stem : stems) {
                Path obj = objByStem.get(stem);
                if (obj == null) {
                    skipped++;
                    continue;
                }
                ObjMesh m0 = ObjMesh.load(obj);
                remapTreeMaterials(stem, m0);
                for (ObjMesh.MaterialRange rg : m0.ranges) {
                    String[] tm = TREE_MATERIALS.get(rg.material);
                    if (tm != null) {
                        bakeTexByMat.put(rg.material, tm[0]);
                        bakeBlendByMat.put(rg.material, new float[]{Float.parseFloat(tm[1]), Float.parseFloat(tm[2])});
                    }
                }
                int lod0Index = meshCount;
                writeMesh(dm, stem, m0);
                meshIndexByStem.put(stem, meshCount++);

                int lod1Index = -1;
                Path lod1Obj = objByStem.get(stem + "_LOD1");
                if (lod1Obj != null) {
                    ObjMesh m1 = ObjMesh.load(lod1Obj);
                    lod1Index = meshCount;
                    writeMesh(dm, stem + "_LOD1", m1);
                    meshIndexByStem.put(stem + "_LOD1", meshCount++);
                } else {
                    ObjMesh gen = generateLod(m0, LOD1_RATIO, LOD1_ERROR);
                    if (gen != null) {
                        lod1Index = meshCount;
                        writeMesh(dm, stem + "_LOD1", gen);
                        meshIndexByStem.put(stem + "_LOD1", meshCount++);
                        generatedLods++;
                        trisBefore += m0.indices.length / 3;
                        trisAfter += gen.indices.length / 3;
                    }
                }

                int lod2Index = -1;
                if (stem.startsWith("G3_Tree_") && m0.indices.length / 3 >= IMPOSTOR_MIN_TRIANGLES) {
                    ImpostorBaker.Result ir = baker.bake(m0);
                    String texBase = "imp_" + stem;
                    Path png = impostorDir.resolve(texBase + ".png");
                    ImpostorBaker.writePng(ir.argb, ImpostorBaker.GRID * ImpostorBaker.TILE, png);
                    IMPOSTOR_SOURCES.put(texBase, png);
                    String matName = "__imp_" + stem;
                    IMPOSTOR_MATERIALS.put(matName, texBase);
                    lod2Index = meshCount;
                    writeMesh(dm, stem + "_IMP", impostorQuad(ir, matName));
                    meshIndexByStem.put(stem + "_IMP", meshCount++);
                    bakedImpostors++;
                }

                int shadowIndex = -1;
                ObjMesh proxy = generateLod(m0, SHADOW_PROXY_RATIO, 0.5f, true, SHADOW_PROXY_MIN_TRIANGLES);
                if (proxy != null) {
                    shadowIndex = meshCount;
                    writeMesh(dm, stem + "_SHD", proxy);
                    meshIndexByStem.put(stem + "_SHD", meshCount++);
                    proxyCount++;
                    proxyTris += proxy.indices.length / 3;
                }

                meshsetStems.add(stem);
                meshsetBounds.add(meshBounds(m0));
                meshsetMeshIndices.add(new int[]{lod0Index, lod1Index, lod2Index, shadowIndex});

                if (++done % 500 == 0) {
                    System.out.println("[cook] meshes " + done + "/" + stems.size());
                }
            }
            dm.flush();

            // patch mesh count at offset 4 (little-endian)
            try (var ch = Files.newByteChannel(cmeshPath, java.nio.file.StandardOpenOption.WRITE)) {
                ByteBuffer countBuf = ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(meshCount);
                countBuf.flip();
                ch.position(4);
                ch.write(countBuf);
            }
            System.out.println("[cook] baked " + bakedImpostors + " impostors, " + proxyCount + " shadow proxies (" + proxyTris / 1000 + "k tris)");
            System.out.println("[cook] generated LOD1 for " + generatedLods + " meshsets: " + trisBefore / 1000 + "k -> " + trisAfter / 1000 + "k tris");
            System.out.println("[cook] meshes.cmesh written: " + meshCount + " meshes, skipped(no obj)=" + skipped
                + ", " + Files.size(cmeshPath) / 1024 / 1024 + " MB");
        }

        // pass 2: instances.cinst
        Path cinstPath = out.resolve("instances.cinst");
        LEWriter di;
        try (CountedOutputStream cos = new CountedOutputStream(Files.newOutputStream(cinstPath))) {
            di = new LEWriter(cos);
            di.writeInt(CINST_MAGIC);
            di.writeInt(meshsetStems.size());
            ByteBuffer buf = ByteBuffer.allocate(1 << 20).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < meshsetStems.size(); i++) {
                String stem = meshsetStems.get(i);
                List<float[]> matrices = instancesByMesh.get(stem);
                writeUtf(di, stem);
                di.writeInt(meshsetMeshIndices.get(i)[0]);
                di.writeInt(meshsetMeshIndices.get(i)[1]);
                di.writeInt(meshsetMeshIndices.get(i)[2]);
                di.writeInt(meshsetMeshIndices.get(i)[3]);
                di.writeInt(matrices.size());
                matrices = writeCellTable(di, matrices, meshsetBounds.get(i));
                for (float[] m : matrices) {
                    for (float v : m) {
                        if (buf.remaining() < 4) {
                            buf.flip();
                            di.write(buf.array(), 0, buf.limit());
                            buf.clear();
                        }
                        buf.putFloat(v);
                    }
                }
                // flush after EVERY meshset: headers go straight to the stream,
                // so matrix data must never be reordered past the next header
                buf.flip();
                di.write(buf.array(), 0, buf.limit());
                buf.clear();
            }
            di.flush();
            System.out.println("[cook] instances.cinst written: " + meshsetStems.size() + " meshsets, "
                + Files.size(cinstPath) / 1024 / 1024 + " MB");
        }

        // pass 3: materials.cmat
        writeMaterials(root, out);

        // pass 4: textures -> BC7 DDS (parallel external encoder)
        cookTextures(root, out);

        LightCook.cook(Path.of(root + "/assets_extracted/lights.tsv"), out.resolve("lights.clit"));
        SkyCook.cookAll(Path.of(root + "/assets_src/sky"), out.resolve("sky"));

        System.out.println("[cook] done in " + (System.nanoTime() - t0) / 1_000_000_000.0 + "s");
    }

    /**
     * Encodes every texture referenced by the texture map to BC7 DDS using the
     * native bc7tool (tools-cook/native/bc7tool). Parallel across cores; skips
     * textures whose DDS is already up to date.
     */
    private static void cookTextures(String root, Path out) {
        Path texOut = out.resolve("textures");
        try {
            Files.createDirectories(texOut);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        java.util.Set<String> bases = new java.util.TreeSet<>();
        try {
            for (String line : Files.readAllLines(Path.of(root + "/manifests/hipoly_textures.tsv"))) {
                String[] t = line.split("\t");
                if (t.length >= 4 && t[3].equals("ok") && !t[1].isEmpty()) {
                    bases.add(t[1]);
                }
            }
        } catch (IOException e) {
            System.out.println("[cook] texture map missing: " + e);
        }
        bases.add("G3_Special_Water_01_Normal_01");
        bases.addAll(IMPOSTOR_SOURCES.keySet());
        for (String[] tm : TREE_MATERIALS.values()) bases.add(tm[0]);

        String tool = Path.of("tools-cook/native/bc7tool/bc7tool").toAbsolutePath().toString();
        if (!Files.exists(Path.of(tool))) {
            System.out.println("[cook] bc7tool binary missing at " + tool + " - skipping texture cooking");
            return;
        }

        List<String> work = new ArrayList<>();
        for (String base : bases) {
            Path png = IMPOSTOR_SOURCES.getOrDefault(base, Path.of(root + "/decompiled/hipoly/textures_src", base + ".png"));
            Path dds = texOut.resolve(base + ".dds");
            try {
                if (!Files.exists(png)) continue;
                if (Files.exists(dds) && Files.getLastModifiedTime(dds).toMillis() >= Files.getLastModifiedTime(png).toMillis() && isBc7Dds(dds)) continue;
            } catch (IOException ignored) {}
            work.add(base);
        }
        System.out.println("[cook] encoding " + work.size() + "/" + bases.size() + " textures to BC7...");

        int threads = Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger failed = new java.util.concurrent.atomic.AtomicInteger();
        long tt0 = System.nanoTime();
        for (String base : work) {
            pool.submit(() -> {
                try {
                    Path png = IMPOSTOR_SOURCES.getOrDefault(base, Path.of(root + "/decompiled/hipoly/textures_src", base + ".png"));
                    Path dds = texOut.resolve(base + ".dds");
                    Process proc = new ProcessBuilder(tool, png.toString(), dds.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
                    if (proc.waitFor() != 0) {
                        failed.incrementAndGet();
                        Files.deleteIfExists(dds);
                    }
                } catch (Exception e) {
                    failed.incrementAndGet();
                }
                int d = done.incrementAndGet();
                if (d % 50 == 0) System.out.println("[cook] textures " + d + "/" + work.size());
            });
        }
        pool.shutdown();
        try {
            pool.awaitTermination(2, java.util.concurrent.TimeUnit.HOURS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        System.out.println("[cook] textures done in " + (System.nanoTime() - tt0) / 1_000_000_000.0
            + "s: encoded=" + (done.get() - failed.get()) + " failed=" + failed.get());
    }

    /** Returns true when an existing cooked DDS is already the runtime's expected BC7_UNORM/DX10 payload. */
    private static boolean isBc7Dds(Path dds) {
        byte[] header = new byte[132];
        try (java.io.InputStream input = Files.newInputStream(dds)) {
            int read = input.readNBytes(header, 0, header.length);
            if (read < header.length) return false;
        } catch (IOException e) {
            return false;
        }
        java.nio.ByteBuffer buffer = java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        return buffer.getInt(0) == 0x20534444
            && buffer.getInt(84) == 0x30315844
            && buffer.getInt(128) == 98;
    }

    // ---------- entity parse: exact copy of GpuWorld.parseEntities semantics ----------

    private static Map<String, List<float[]>> parseEntities(String root) {
        Map<String, List<float[]>> map = new HashMap<>();
        try {
            for (String manifest : new String[]{
                root + "/manifests/hipoly_entities.json",
                root + "/manifests/veg_entities.json",
                root + "/manifests/tree_entities.json"}) {
                if (!Files.exists(Path.of(manifest))) continue;
                System.out.println("[cook] parsing " + manifest);
                InputStream in = Files.newInputStream(Path.of(manifest));
                JsonArray arr = JsonParser.parseReader(new java.io.InputStreamReader(in)).getAsJsonArray();
                for (JsonElement el : arr) {
                    JsonObject o = el.getAsJsonObject();
                    if (!o.has("mesh") || o.get("mesh").isJsonNull()) continue;
                    if (o.has("rendering") && !o.get("rendering").getAsBoolean()) continue;
                    String mesh = o.get("mesh").getAsString();
                    if (mesh.toLowerCase(java.util.Locale.ROOT).contains("_depth")) continue;
                    String stem = Path.of(mesh).getFileName().toString().replaceFirst("\\.[^.]+$", "");
                    float[] m12 = null;
                    if (o.has("matrix") && !o.get("matrix").isJsonNull()) {
                        JsonArray ma = o.getAsJsonArray("matrix");
                        m12 = new float[12];
                        for (int i = 0; i < 12; i++) m12[i] = ma.get(i).getAsFloat();
                    }
                    float[] im = G3Transforms.instanceMatrix(m12);
                    map.computeIfAbsent(stem, k -> new ArrayList<>()).add(im);
                }
            }
        } catch (Exception e) {
            throw new RuntimeException("failed to parse entities json", e);
        }
        return map;
    }

    private static Map<String, Path> indexObjs(String root) {
        Map<String, Path> map = new HashMap<>();
        try (var stream = Files.walk(Path.of(root + "/decompiled/hipoly/meshes"))) {
            stream.filter(p -> p.toString().endsWith(".obj")).forEach(p -> {
                String stem = p.getFileName().toString().replaceFirst("\\.obj$", "");
                map.putIfAbsent(stem, p);
            });
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        return map;
    }

    /**
     * Builds a simplified LOD with meshoptimizer: each material range is simplified
     * independently against the shared vertex buffer (so ranges stay contiguous),
     * then unused vertices are compacted away. Returns null when the mesh is too
     * small or simplification gained less than 25%.
     */
    static ObjMesh generateLod(ObjMesh m, float ratio, float error) {
        return generateLod(m, ratio, error, false, LOD_MIN_TRIANGLES);
    }

    /** sloppy = meshopt_simplifySloppy (ignores topology; very aggressive, for shadow proxies). */
    static ObjMesh generateLod(ObjMesh m, float ratio, float error, boolean sloppy, int minTriangles) {
        if (m.indices.length / 3 < minTriangles) return null;
        int vc = m.vertices.length / 12;
        java.nio.FloatBuffer pos = org.lwjgl.system.MemoryUtil.memAllocFloat(m.vertices.length);
        pos.put(m.vertices).flip();
        java.util.List<int[]> newRanges = new ArrayList<>();
        java.util.List<String> mats = new ArrayList<>();
        int total = 0;
        try {
            for (ObjMesh.MaterialRange r : m.ranges) {
                java.nio.IntBuffer src = org.lwjgl.system.MemoryUtil.memAllocInt(r.indexCount);
                java.nio.IntBuffer dst = org.lwjgl.system.MemoryUtil.memAllocInt(r.indexCount);
                try {
                    src.put(m.indices, r.firstIndex, r.indexCount).flip();
                    long target = Math.max(12, (long) (r.indexCount * ratio) / 3 * 3);
                    long n = r.indexCount < 36 ? r.indexCount
                        : sloppy ? org.lwjgl.util.meshoptimizer.MeshOptimizer.meshopt_simplifySloppy(dst, src, pos, vc, 48, null, target, error, null)
                        : org.lwjgl.util.meshoptimizer.MeshOptimizer.meshopt_simplify(dst, src, pos, vc, 48, target, error, 0, null);
                    int[] out = new int[(int) n];
                    if (r.indexCount < 36) src.get(out, 0, (int) n); else dst.get(out, 0, (int) n);
                    if (out.length == 0) continue; // fully collapsed range: drop it
                    newRanges.add(out);
                    mats.add(r.material);
                    total += out.length;
                } finally {
                    org.lwjgl.system.MemoryUtil.memFree(src);
                    org.lwjgl.system.MemoryUtil.memFree(dst);
                }
            }
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(pos);
        }
        if (total < 3 || total > m.indices.length * 0.75) return null;

        int[] remap = new int[vc];
        java.util.Arrays.fill(remap, -1);
        int used = 0;
        for (int[] ix : newRanges) for (int v : ix) if (remap[v] < 0) remap[v] = used++;
        ObjMesh o = new ObjMesh();
        o.vertices = new float[used * 12];
        for (int v = 0; v < vc; v++) {
            if (remap[v] >= 0) System.arraycopy(m.vertices, v * 12, o.vertices, remap[v] * 12, 12);
        }
        o.indices = new int[total];
        o.ranges = new ObjMesh.MaterialRange[newRanges.size()];
        int w = 0;
        for (int i = 0; i < newRanges.size(); i++) {
            int first = w;
            for (int v : newRanges.get(i)) o.indices[w++] = remap[v];
            o.ranges[i] = new ObjMesh.MaterialRange(mats.get(i), first, w - first);
        }
        return o;
    }

    private static void loadTreeMaterials(String root) throws IOException {
        Path tsv = Path.of(root + "/manifests/tree_materials.tsv");
        if (!Files.exists(tsv)) return;
        for (String line : Files.readAllLines(tsv)) {
            if (line.startsWith("#")) continue;
            String[] t = line.split("\t", -1);
            if (t.length >= 3) TREE_TEXTURE_BY_STEM.put(t[0], new String[]{t[1], t[2]});
        }
    }

    /**
     * Baked SpeedTree OBJs use three generic material names. Give each tree its real
     * textures: bark -> its bark texture (opaque); leaves/fronds -> the composite atlas
     * (alpha-tested, blend mode 1, ref 128).
     */
    private static void remapTreeMaterials(String stem, ObjMesh m) {
        String[] tex = TREE_TEXTURE_BY_STEM.get(stem);
        if (tex == null) return;
        for (int i = 0; i < m.ranges.length; i++) {
            ObjMesh.MaterialRange r = m.ranges[i];
            String name = r.material, nn = null;
            if (name.equals("SptTreeBark") && !tex[0].isEmpty()) {
                nn = "__spt_bark_" + tex[0];
                TREE_MATERIALS.put(nn, new String[]{tex[0], "0", "0"});
            } else if ((name.equals("SptTreeLeaves") || name.equals("SptTreeFronds")) && !tex[1].isEmpty()) {
                nn = "__spt_comp_" + tex[1];
                TREE_MATERIALS.put(nn, new String[]{tex[1], "1", "128"});
            }
            if (nn != null) m.ranges[i] = new ObjMesh.MaterialRange(nn, r.firstIndex, r.indexCount);
        }
    }

    private static Map<String, String> loadTextureMapForBake(String root) throws IOException {
        Map<String, String> m = new HashMap<>();
        for (String line : Files.readAllLines(Path.of(root + "/manifests/hipoly_textures.tsv"))) {
            String[] t = line.split("\t");
            if (t.length >= 4 && t[3].equals("ok") && !t[1].isEmpty()) m.put(t[0], t[1]);
        }
        return m;
    }

    private static Map<String, float[]> loadBlendMapForBake(String root) throws IOException {
        Map<String, float[]> m = new HashMap<>();
        for (String line : Files.readAllLines(Path.of(root + "/manifests/material_blendmodes.tsv"))) {
            String[] t = line.split("\t");
            if (t.length >= 3) m.put(t[0], new float[]{Float.parseFloat(t[1]), Float.parseFloat(t[2])});
        }
        return m;
    }

    /**
     * One-quad impostor mesh. Vertex layout is overloaded for the impostor shader path:
     * pos = (corner x, corner y, local radius), normal = local bounds center, uv = corner uv.
     */
    private static ObjMesh impostorQuad(ImpostorBaker.Result ir, String material) {
        ObjMesh q = new ObjMesh();
        float[][] corners = {{-1, -1}, {1, -1}, {1, 1}, {-1, 1}};
        q.vertices = new float[4 * 12];
        for (int i = 0; i < 4; i++) {
            int o = i * 12;
            q.vertices[o] = corners[i][0];
            q.vertices[o + 1] = corners[i][1];
            q.vertices[o + 2] = ir.radius;
            q.vertices[o + 3] = ir.center[0];
            q.vertices[o + 4] = ir.center[1];
            q.vertices[o + 5] = ir.center[2];
            q.vertices[o + 6] = corners[i][0] * 0.5f + 0.5f;
            q.vertices[o + 7] = corners[i][1] * 0.5f + 0.5f;
            q.vertices[o + 8] = 0; q.vertices[o + 9] = 0; q.vertices[o + 10] = 0; q.vertices[o + 11] = 1;
        }
        q.indices = new int[]{0, 1, 2, 0, 2, 3};
        q.ranges = new ObjMesh.MaterialRange[]{new ObjMesh.MaterialRange(material, 0, 6)};
        return q;
    }

    /** lod0 bounding sphere [cx,cy,cz,radius]: AABB center + half diagonal (same as writeMesh). */
    private static float[] meshBounds(ObjMesh m) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < m.vertices.length; i += 12) {
            minX = Math.min(minX, m.vertices[i]);     maxX = Math.max(maxX, m.vertices[i]);
            minY = Math.min(minY, m.vertices[i + 1]); maxY = Math.max(maxY, m.vertices[i + 1]);
            minZ = Math.min(minZ, m.vertices[i + 2]); maxZ = Math.max(maxZ, m.vertices[i + 2]);
        }
        float dx = maxX - minX, dy = maxY - minY, dz = maxZ - minZ;
        return new float[]{(minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2,
            (float) Math.sqrt(dx * dx + dy * dy + dz * dz) / 2};
    }

    /**
     * Groups a meshset's instances into CELL_SIZE x CELL_SIZE (xy) cells by world
     * bounds-sphere center, writes the cell table (count, then per cell: firstInstance,
     * instanceCount, AABB min/max expanded by each instance's world radius) and returns
     * the instances reordered cell-contiguously (sorted by cell key for determinism).
     */
    private static List<float[]> writeCellTable(LEWriter di, List<float[]> matrices, float[] b) throws IOException {
        int n = matrices.size();
        long[] keys = new long[n];
        float[][] wc = new float[n][4]; // world center xyz + radius
        for (int i = 0; i < n; i++) {
            float[] m = matrices.get(i);
            float x = m[0]*b[0] + m[4]*b[1] + m[8]*b[2]  + m[12];
            float y = m[1]*b[0] + m[5]*b[1] + m[9]*b[2]  + m[13];
            float z = m[2]*b[0] + m[6]*b[1] + m[10]*b[2] + m[14];
            float sx = m[0]*m[0] + m[1]*m[1] + m[2]*m[2];
            float sy = m[4]*m[4] + m[5]*m[5] + m[6]*m[6];
            float sz = m[8]*m[8] + m[9]*m[9] + m[10]*m[10];
            wc[i] = new float[]{x, y, z, b[3] * (float) Math.sqrt(Math.max(sx, Math.max(sy, sz)))};
            long cx = (long) Math.floor(x / CELL_SIZE), cy = (long) Math.floor(y / CELL_SIZE);
            keys[i] = ((cx + 32768) << 20) | (cy + 32768);
        }
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, c) -> Long.compare(keys[a], keys[c]));

        List<float[]> sorted = new ArrayList<>(n);
        List<float[]> cells = new ArrayList<>(); // [first, count, minx,miny,minz,maxx,maxy,maxz]
        float[] cur = null;
        long curKey = Long.MIN_VALUE;
        for (int k = 0; k < n; k++) {
            int i = order[k];
            sorted.add(matrices.get(i));
            float[] w = wc[i];
            if (keys[i] != curKey) {
                curKey = keys[i];
                cur = new float[]{k, 0, Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
                cells.add(cur);
            }
            cur[1]++;
            cur[2] = Math.min(cur[2], w[0] - w[3]); cur[5] = Math.max(cur[5], w[0] + w[3]);
            cur[3] = Math.min(cur[3], w[1] - w[3]); cur[6] = Math.max(cur[6], w[1] + w[3]);
            cur[4] = Math.min(cur[4], w[2] - w[3]); cur[7] = Math.max(cur[7], w[2] + w[3]);
        }
        di.writeInt(cells.size());
        for (float[] c : cells) {
            di.writeInt((int) c[0]);
            di.writeInt((int) c[1]);
            for (int k = 2; k < 8; k++) di.writeFloat(c[k]);
        }
        return sorted;
    }

    private static void writeMesh(LEWriter dm, String stem, ObjMesh m) throws IOException {
        writeUtf(dm, stem);
        int vertexCount = m.vertices.length / 12;
        dm.writeInt(vertexCount);
        dm.writeInt(m.indices.length);
        // bounds: AABB center + half-diagonal sphere (same as GpuWorld.computeBounds)
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < m.vertices.length; i += 12) {
            minX = Math.min(minX, m.vertices[i]);     maxX = Math.max(maxX, m.vertices[i]);
            minY = Math.min(minY, m.vertices[i + 1]); maxY = Math.max(maxY, m.vertices[i + 1]);
            minZ = Math.min(minZ, m.vertices[i + 2]); maxZ = Math.max(maxZ, m.vertices[i + 2]);
        }
        dm.writeFloat((minX + maxX) / 2);
        dm.writeFloat((minY + maxY) / 2);
        dm.writeFloat((minZ + maxZ) / 2);
        float dx = maxX - minX, dy = maxY - minY, dz = maxZ - minZ;
        dm.writeFloat((float) Math.sqrt(dx * dx + dy * dy + dz * dz) / 2);

        dm.writeInt(m.ranges.length);
        for (ObjMesh.MaterialRange r : m.ranges) {
            writeUtf(dm, r.material);
            dm.writeInt(r.firstIndex);
            dm.writeInt(r.indexCount);
        }

        // vertex + index blobs in chunks
        ByteBuffer buf = ByteBuffer.allocate(1 << 20).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (float v : m.vertices) {
            if (buf.remaining() < 4) {
                buf.flip();
                dm.write(buf.array(), 0, buf.limit());
                buf.clear();
            }
            buf.putFloat(v);
        }
        for (int v : m.indices) {
            if (buf.remaining() < 4) {
                buf.flip();
                dm.write(buf.array(), 0, buf.limit());
                buf.clear();
            }
            buf.putInt(v);
        }
        // tangent stream: vec4 per vertex (xyz tangent, w = bitangent handedness)
        for (float v : computeTangents(m)) {
            if (buf.remaining() < 4) {
                buf.flip();
                dm.write(buf.array(), 0, buf.limit());
                buf.clear();
            }
            buf.putFloat(v);
        }
        buf.flip();
        dm.write(buf.array(), 0, buf.limit());
    }

    /**
     * Per-vertex tangents from UV gradients: accumulate per-triangle tangent and
     * bitangent (area/angle-agnostic), then Gram-Schmidt against the vertex normal.
     * w = +1/-1 so that bitangent = cross(normal, tangent) * w. Degenerate UVs fall
     * back to an arbitrary vector perpendicular to the normal.
     */
    static float[] computeTangents(ObjMesh m) {
        int vc = m.vertices.length / 12;
        float[] tan = new float[vc * 3], bit = new float[vc * 3];
        for (int i = 0; i + 2 < m.indices.length; i += 3) {
            int a = m.indices[i], b = m.indices[i + 1], c = m.indices[i + 2];
            float[] V = m.vertices;
            float e1x = V[b*12]-V[a*12], e1y = V[b*12+1]-V[a*12+1], e1z = V[b*12+2]-V[a*12+2];
            float e2x = V[c*12]-V[a*12], e2y = V[c*12+1]-V[a*12+1], e2z = V[c*12+2]-V[a*12+2];
            float du1 = V[b*12+6]-V[a*12+6], dv1 = V[b*12+7]-V[a*12+7];
            float du2 = V[c*12+6]-V[a*12+6], dv2 = V[c*12+7]-V[a*12+7];
            float det = du1 * dv2 - du2 * dv1;
            if (Math.abs(det) < 1e-12f) continue;
            float r = 1f / det;
            float tx = (e1x*dv2 - e2x*dv1) * r, ty = (e1y*dv2 - e2y*dv1) * r, tz = (e1z*dv2 - e2z*dv1) * r;
            float bx = (e2x*du1 - e1x*du2) * r, by = (e2y*du1 - e1y*du2) * r, bz = (e2z*du1 - e1z*du2) * r;
            for (int v : new int[]{a, b, c}) {
                tan[v*3] += tx; tan[v*3+1] += ty; tan[v*3+2] += tz;
                bit[v*3] += bx; bit[v*3+1] += by; bit[v*3+2] += bz;
            }
        }
        float[] out = new float[vc * 4];
        for (int v = 0; v < vc; v++) {
            float nx = m.vertices[v*12+3], ny = m.vertices[v*12+4], nz = m.vertices[v*12+5];
            float tx = tan[v*3], ty = tan[v*3+1], tz = tan[v*3+2];
            float d = nx*tx + ny*ty + nz*tz;
            tx -= nx*d; ty -= ny*d; tz -= nz*d;
            float len = (float) Math.sqrt(tx*tx + ty*ty + tz*tz);
            if (len < 1e-8f) {
                // arbitrary perpendicular
                if (Math.abs(nx) < 0.9f) { tx = 0; ty = -nz; tz = ny; } else { tx = nz; ty = 0; tz = -nx; }
                len = (float) Math.sqrt(tx*tx + ty*ty + tz*tz);
                if (len < 1e-8f) { tx = 1; ty = 0; tz = 0; len = 1; }
            }
            tx /= len; ty /= len; tz /= len;
            // handedness: compare accumulated bitangent with cross(n, t)
            float cx = ny*tz - nz*ty, cy = nz*tx - nx*tz, cz = nx*ty - ny*tx;
            float w = (cx*bit[v*3] + cy*bit[v*3+1] + cz*bit[v*3+2]) < 0f ? -1f : 1f;
            out[v*4] = tx; out[v*4+1] = ty; out[v*4+2] = tz; out[v*4+3] = w;
        }
        return out;
    }

    private static void writeMaterials(String root, Path out) throws IOException {
        Map<String, String> texByMat = new HashMap<>();
        try {
            for (String line : Files.readAllLines(Path.of(root + "/manifests/hipoly_textures.tsv"))) {
                String[] t = line.split("\t");
                if (t.length >= 4 && t[3].equals("ok") && !t[1].isEmpty()) {
                    texByMat.put(t[0], t[1]);
                }
            }
        } catch (IOException e) {
            System.out.println("[cook] texture map missing: " + e);
        }
        Map<String, float[]> blendByMat = new HashMap<>();
        try {
            for (String line : Files.readAllLines(Path.of(root + "/manifests/material_blendmodes.tsv"))) {
                String[] t = line.split("\t");
                if (t.length >= 3) {
                    blendByMat.put(t[0], new float[]{Float.parseFloat(t[1]), Float.parseFloat(t[2])});
                }
            }
        } catch (IOException e) {
            System.out.println("[cook] blendmode map missing: " + e);
        }

        for (Map.Entry<String, String[]> e : TREE_MATERIALS.entrySet()) {
            texByMat.put(e.getKey(), e.getValue()[0]);
            blendByMat.put(e.getKey(), new float[]{Float.parseFloat(e.getValue()[1]), Float.parseFloat(e.getValue()[2])});
        }
        for (Map.Entry<String, String> e : IMPOSTOR_MATERIALS.entrySet()) {
            texByMat.put(e.getKey(), e.getValue());
            blendByMat.put(e.getKey(), new float[]{1f, 128f});
        }
        java.util.Set<String> names = new java.util.TreeSet<>();
        names.addAll(texByMat.keySet());
        names.addAll(blendByMat.keySet());

        Path cmatPath = out.resolve("materials.cmat");
        try (OutputStream fos = Files.newOutputStream(cmatPath)) {
            LEWriter dm = new LEWriter(new BufferedOutputStream(fos));
            dm.writeInt(CMAT_MAGIC);
            dm.writeInt(names.size());
            for (String name : names) {
                writeUtf(dm, name);
                writeUtf(dm, texByMat.getOrDefault(name, ""));
                float[] blend = blendByMat.getOrDefault(name, new float[]{0f, 0f});
                dm.writeFloat(blend[0]);
                dm.writeFloat(blend[1]);
            }
            dm.flush(); // BufferedOutputStream wrapper is not closed by try-with-resources
        }
        System.out.println("[cook] materials.cmat written: " + names.size() + " materials");
    }

    private static void writeUtf(LEWriter out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);
        out.writeBytes(bytes);
    }

    /** OutputStream that counts bytes (kept for potential chunked flushing). */
    private static class CountedOutputStream extends OutputStream {
        private final OutputStream delegate;
        long count;
        CountedOutputStream(OutputStream delegate) {
            this.delegate = new BufferedOutputStream(delegate, 1 << 20);
        }
        @Override
        public void write(int b) throws IOException {
            delegate.write(b);
            count++;
        }
        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            delegate.write(b, off, len);
            count += len;
        }
        @Override
        public void flush() throws IOException {
            delegate.flush();
        }
        @Override
        public void close() throws IOException {
            delegate.close();
        }
    }
}
