package ca.artemis.game.world;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import ca.artemis.game.RuntimePaths;
import ca.artemis.game.assets.G3Node;
import ca.artemis.game.assets.G3Vegetation;
import ca.artemis.game.assets.G3Vfs;

/**
 * Persistent, asset-free metadata index of the original world.
 *
 * The cache contains transforms, resource names, sector coordinates, vegetation
 * placement parameters, and point-light parameters. It deliberately does not
 * contain mesh, texture, or other asset payload bytes. Generated files live in
 * the user cache directory because they are derived from Gothic 3 data.
 */
final class WorldIndex {
    private static final int MAGIC = 0x41335749; // A3WI
    private static final int VERSION = 1;

    static final int KIND_STATIC = 1;
    static final int KIND_DYNAMIC = 2;
    static final int KIND_BACKDROP_TERRAIN = 3;
    static final int KIND_BACKDROP_WATER = 4;
    static final int KIND_BACKDROP_OBJECT = 5;
    static final int KIND_BACKDROP_BORDER = 6;
    static final int KIND_BACKDROP_OCEAN = 7;

    static final int FLAG_OUTDOOR_SYSDYN = 1;

    private static final int RENDER_RECORD_SIZE = 68;
    private static final int VEGETATION_RECORD_SIZE = 72;
    private static final int LIGHT_RECORD_SIZE = 52;

    private static final String[] BACKDROP_NODES = {
        "g3_world_01/world/_level/g3_world_lowpoly_01_levelmesh_01/g3_world_lowpoly_landscape_01_spg.node",
        "g3_world_01/world/_level/g3_world_lowpoly_01_levelmesh_01/g3_world_lowpoly_01_levelmesh_01_spat.node",
        "g3_world_01/world/_level/g3_world_oceanmeshes_01/g3_world_border_01_spg.node",
        "g3_world_01/world/_level/g3_world_oceanmeshes_01/g3_world_oceanmeshes_01_shyb.node"
    };

    private final byte[] bytes;
    private final String[] strings;
    private final int renderCount;
    private final int vegetationCount;
    private final int lightCount;
    private final int candidateNodes;
    private final int parsedNodes;
    private final long entityCount;
    private final int renderOffset;
    private final int vegetationOffset;
    private final int lightOffset;
    private final Path cacheFile;
    private final boolean warm;
    private volatile SectorLookup sectorLookup;

    private WorldIndex(byte[] bytes, String[] strings, int renderCount, int vegetationCount, int lightCount,
            int candidateNodes, int parsedNodes, long entityCount, int renderOffset, int vegetationOffset,
            int lightOffset, Path cacheFile, boolean warm) {
        this.bytes = bytes;
        this.strings = strings;
        this.renderCount = renderCount;
        this.vegetationCount = vegetationCount;
        this.lightCount = lightCount;
        this.candidateNodes = candidateNodes;
        this.parsedNodes = parsedNodes;
        this.entityCount = entityCount;
        this.renderOffset = renderOffset;
        this.vegetationOffset = vegetationOffset;
        this.lightOffset = lightOffset;
        this.cacheFile = cacheFile;
        this.warm = warm;
    }

    int renderCount() { return renderCount; }
    int vegetationCount() { return vegetationCount; }
    int lightCount() { return lightCount; }
    int candidateNodes() { return candidateNodes; }
    int parsedNodes() { return parsedNodes; }
    long entityCount() { return entityCount; }
    Path cacheFile() { return cacheFile; }
    boolean warm() { return warm; }

    String string(int id) {
        return id >= 0 && id < strings.length ? strings[id] : "";
    }

    RenderCursor renderRecords() {
        return new RenderCursor(slice(renderOffset, renderCount * RENDER_RECORD_SIZE));
    }

    VegetationCursor vegetationRecords() {
        return new VegetationCursor(slice(vegetationOffset, vegetationCount * VEGETATION_RECORD_SIZE));
    }

    LightCursor lightRecords() {
        return new LightCursor(slice(lightOffset, lightCount * LIGHT_RECORD_SIZE));
    }

    /** Lazily built in-memory sector lookup. Rows are stable record numbers in the cache. */
    SectorLookup sectors() {
        SectorLookup result = sectorLookup;
        if (result == null) {
            synchronized (this) {
                result = sectorLookup;
                if (result == null) {
                    result = buildSectorLookup();
                    sectorLookup = result;
                }
            }
        }
        return result;
    }

    RenderCursor renderRecord(int row) {
        if (row < 0 || row >= renderCount) throw new IndexOutOfBoundsException("render row " + row);
        RenderCursor cursor = new RenderCursor(slice(renderOffset + row * RENDER_RECORD_SIZE, RENDER_RECORD_SIZE));
        cursor.next();
        return cursor;
    }

    VegetationCursor vegetationRecord(int row) {
        if (row < 0 || row >= vegetationCount) throw new IndexOutOfBoundsException("vegetation row " + row);
        VegetationCursor cursor = new VegetationCursor(slice(vegetationOffset + row * VEGETATION_RECORD_SIZE, VEGETATION_RECORD_SIZE));
        cursor.next();
        return cursor;
    }

    LightCursor lightRecord(int row) {
        if (row < 0 || row >= lightCount) throw new IndexOutOfBoundsException("light row " + row);
        LightCursor cursor = new LightCursor(slice(lightOffset + row * LIGHT_RECORD_SIZE, LIGHT_RECORD_SIZE));
        cursor.next();
        return cursor;
    }

    private SectorLookup buildSectorLookup() {
        long started = System.nanoTime();
        SectorLookup lookup = new SectorLookup();
        ByteBuffer render = slice(renderOffset, renderCount * RENDER_RECORD_SIZE);
        for (int row = 0; row < renderCount; row++) {
            int base = row * RENDER_RECORD_SIZE;
            int kind = render.get(base) & 0xff;
            if (kind != KIND_STATIC && kind != KIND_DYNAMIC) continue;
            int sourceX = render.getInt(base + 4);
            int sourceZ = render.getInt(base + 8);
            int cellX;
            int cellZ;
            if (sourceX != Integer.MIN_VALUE && sourceZ != Integer.MIN_VALUE) {
                cellX = Math.floorDiv(sourceX, 10_000);
                cellZ = Math.floorDiv(sourceZ, 10_000);
            } else {
                cellX = Math.floorDiv((int) Math.floor(Float.intBitsToFloat(render.getInt(base + 56))), 10_000);
                cellZ = Math.floorDiv((int) Math.floor(Float.intBitsToFloat(render.getInt(base + 64))), 10_000);
            }
            lookup.addRender(cellX, cellZ, row);
        }
        ByteBuffer vegetation = slice(vegetationOffset, vegetationCount * VEGETATION_RECORD_SIZE);
        for (int row = 0; row < vegetationCount; row++) {
            int base = row * VEGETATION_RECORD_SIZE;
            int sourceX = vegetation.getInt(base);
            int sourceZ = vegetation.getInt(base + 4);
            if (sourceX == Integer.MIN_VALUE || sourceZ == Integer.MIN_VALUE) continue;
            lookup.addVegetation(Math.floorDiv(sourceX, 10_000), Math.floorDiv(sourceZ, 10_000), row);
        }
        ByteBuffer lights = slice(lightOffset, lightCount * LIGHT_RECORD_SIZE);
        for (int row = 0; row < lightCount; row++) {
            int base = row * LIGHT_RECORD_SIZE;
            float x = lights.getFloat(base + 12);
            float z = lights.getFloat(base + 20);
            lookup.addLight(Math.floorDiv((int) Math.floor(x), 10_000), Math.floorDiv((int) Math.floor(z), 10_000), row);
        }
        lookup.freeze();
        System.out.printf(Locale.ROOT, "[original] world sector index built in %.3fs: sectors=%d render=%d vegetation=%d lights=%d%n",
            (System.nanoTime() - started) / 1e9, lookup.sectorCount(), lookup.renderRows, lookup.vegetationRows, lookup.lightRows);
        return lookup;
    }

    private ByteBuffer slice(int offset, int length) {
        ByteBuffer buffer = ByteBuffer.wrap(bytes, offset, length).order(ByteOrder.BIG_ENDIAN);
        return buffer.slice().order(ByteOrder.BIG_ENDIAN);
    }

    static WorldIndex openOrBuild(G3Vfs vfs, Path dataDirectory, boolean forceRebuild) throws IOException {
        Path file = cacheFilePath();
        String fingerprint = cacheFingerprint(dataDirectory);
        if (!forceRebuild && Files.isRegularFile(file)) {
            try {
                WorldIndex index = read(file, fingerprint, true);
                return index;
            } catch (Exception e) {
                System.out.println("[original] world index cache invalid, rebuilding: " + e.getMessage());
            }
        }
        build(vfs, dataDirectory, file, fingerprint);
        return read(file, fingerprint, false);
    }

    static Path cacheFilePath() {
        return RuntimePaths.cacheDirectory().resolve("gothic3-world-index-v" + VERSION + ".bin");
    }

    private static WorldIndex read(Path file, String expectedFingerprint, boolean warm) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN);
        if (bytes.length < 64 || in.getInt() != MAGIC) throw new IOException("bad magic");
        int version = in.getInt();
        if (version != VERSION) throw new IOException("version " + version);
        int fingerprintLength = in.getInt();
        if (fingerprintLength < 0 || fingerprintLength > 4096 || in.remaining() < fingerprintLength) {
            throw new IOException("bad fingerprint length");
        }
        byte[] fingerprintBytes = new byte[fingerprintLength];
        in.get(fingerprintBytes);
        String fingerprint = new String(fingerprintBytes, StandardCharsets.UTF_8);
        if (!fingerprint.equals(expectedFingerprint)) throw new IOException("archive fingerprint changed");
        int stringCount = in.getInt();
        int renderCount = in.getInt();
        int vegetationCount = in.getInt();
        int lightCount = in.getInt();
        int candidateNodes = in.getInt();
        int parsedNodes = in.getInt();
        long entityCount = in.getLong();
        if (stringCount < 0 || stringCount > 1_000_000 || renderCount < 0 || vegetationCount < 0 || lightCount < 0) {
            throw new IOException("bad counts");
        }
        String[] strings = new String[stringCount];
        for (int i = 0; i < stringCount; i++) {
            int length = in.getInt();
            if (length < 0 || length > 8192 || in.remaining() < length) throw new IOException("bad string table");
            byte[] stringBytes = new byte[length];
            in.get(stringBytes);
            strings[i] = new String(stringBytes, StandardCharsets.UTF_8);
        }
        int renderOffset = in.position();
        long vegetationOffsetLong = (long) renderOffset + (long) renderCount * RENDER_RECORD_SIZE;
        long lightOffsetLong = vegetationOffsetLong + (long) vegetationCount * VEGETATION_RECORD_SIZE;
        long endLong = lightOffsetLong + (long) lightCount * LIGHT_RECORD_SIZE;
        if (vegetationOffsetLong > Integer.MAX_VALUE || lightOffsetLong > Integer.MAX_VALUE || endLong != bytes.length) {
            throw new IOException("bad record section size");
        }
        return new WorldIndex(bytes, strings, renderCount, vegetationCount, lightCount,
            candidateNodes, parsedNodes, entityCount, renderOffset, (int) vegetationOffsetLong,
            (int) lightOffsetLong, file, warm);
    }

    private static void build(G3Vfs vfs, Path dataDirectory, Path file, String fingerprint) throws IOException {
        long started = System.nanoTime();
        System.out.println("[original] building world index cache " + file);
        Builder builder = new Builder(vfs, fingerprint);
        builder.scanNodes();
        Files.createDirectories(file.getParent());
        Path temporary = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
        boolean moved = false;
        try {
            builder.write(temporary);
            try {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception atomicMoveFailure) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
            moved = true;
        } finally {
            if (!moved) Files.deleteIfExists(temporary);
        }
        System.out.printf(Locale.ROOT,
            "[original] world index built in %.2fs: nodes=%d entities=%d render=%d vegetation=%d lights=%d size=%.1fMiB%n",
            (System.nanoTime() - started) / 1e9, builder.parsedNodes, builder.entityCount,
            builder.renderCount(), builder.vegetationCount(), builder.lightCount(),
            Files.size(file) / 1048576.0);
    }

    private static String cacheFingerprint(Path dataDirectory) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            List<Path> archives = new ArrayList<>();
            try (var stream = Files.list(dataDirectory)) {
                stream.filter(Files::isRegularFile).forEach(path -> {
                    String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
                    if (name.endsWith(".pak") || name.matches(".*\\.p\\d\\d$")) archives.add(path);
                });
            }
            archives.sort((a, b) -> a.getFileName().toString().compareToIgnoreCase(b.getFileName().toString()));
            for (Path archive : archives) {
                String row = archive.getFileName() + ":" + Files.size(archive) + ":" + Files.getLastModifiedTime(archive).toMillis() + "\n";
                digest.update(row.getBytes(StandardCharsets.UTF_8));
            }
            for (String parserClass : PARSER_FINGERPRINT_CLASSES) updateClassFingerprint(digest, parserClass);
            byte[] hash = digest.digest();
            StringBuilder out = new StringBuilder(hash.length * 2);
            for (byte b : hash) out.append(String.format("%02x", b & 0xff));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }

    private static final String[] PARSER_FINGERPRINT_CLASSES = {
        WorldIndex.class.getName(),
        Builder.class.getName(),
        SectorLookup.class.getName(),
        IntRows.class.getName(),
        RenderCursor.class.getName(),
        VegetationCursor.class.getName(),
        LightCursor.class.getName(),
        G3Node.class.getName(),
        G3Node.Entity.class.getName(),
        G3Node.Property.class.getName(),
        G3Node.PropertySet.class.getName(),
        "ca.artemis.game.assets.G3Node$Reader",
        G3Transforms.class.getName(),
        G3Vegetation.class.getName(),
        "ca.artemis.game.assets.G3Vegetation$Mesh",
        "ca.artemis.game.assets.G3Vegetation$Placement",
        "ca.artemis.game.assets.G3Vegetation$Reader",
        G3Vfs.class.getName(),
        "ca.artemis.game.assets.G3Vfs$ArchiveLayer",
        "ca.artemis.game.assets.G3Vfs$Asset"
    };

    private static void updateClassFingerprint(MessageDigest digest, String className) throws IOException {
        String resource = className.replace('.', '/') + ".class";
        ClassLoader loader = WorldIndex.class.getClassLoader();
        try (InputStream input = loader == null
                ? ClassLoader.getSystemResourceAsStream(resource)
                : loader.getResourceAsStream(resource)) {
            if (input == null) throw new IOException("class resource unavailable: " + resource);
            digest.update(resource.getBytes(StandardCharsets.UTF_8));
            digest.update(input.readAllBytes());
        }
    }

    /** Fast row lookup by 100 m sector grid cell. Static and vegetation rows use their source sector; dynamic rows use position. */
    static final class SectorLookup {
        private final HashMap<Long, IntRows> render = new HashMap<>();
        private final HashMap<Long, IntRows> vegetation = new HashMap<>();
        private final HashMap<Long, IntRows> lights = new HashMap<>();
        private int renderRows;
        private int vegetationRows;
        private int lightRows;
        private boolean frozen;

        private void addRender(int x, int z, int row) {
            render.computeIfAbsent(key(x, z), k -> new IntRows()).add(row);
            renderRows++;
        }

        private void addVegetation(int x, int z, int row) {
            vegetation.computeIfAbsent(key(x, z), k -> new IntRows()).add(row);
            vegetationRows++;
        }

        private void addLight(int x, int z, int row) {
            lights.computeIfAbsent(key(x, z), k -> new IntRows()).add(row);
            lightRows++;
        }

        private void freeze() {
            render.values().forEach(IntRows::freeze);
            vegetation.values().forEach(IntRows::freeze);
            lights.values().forEach(IntRows::freeze);
            frozen = true;
        }

        int renderRowCount() { return renderRows; }
        int vegetationRowCount() { return vegetationRows; }
        int lightRowCount() { return lightRows; }

        int sectorCount() {
            java.util.HashSet<Long> keys = new java.util.HashSet<>(render.keySet());
            keys.addAll(vegetation.keySet());
            keys.addAll(lights.keySet());
            return keys.size();
        }

        int[] renderRows(int cellX, int cellZ) {
            IntRows rows = render.get(key(cellX, cellZ));
            return rows == null ? new int[0] : rows.values();
        }

        int[] vegetationRows(int cellX, int cellZ) {
            IntRows rows = vegetation.get(key(cellX, cellZ));
            return rows == null ? new int[0] : rows.values();
        }

        int[] lightRows(int cellX, int cellZ) {
            IntRows rows = lights.get(key(cellX, cellZ));
            return rows == null ? new int[0] : rows.values();
        }

        boolean frozen() { return frozen; }
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    private static final class IntRows {
        private int[] rows = new int[8];
        private int size;

        void add(int row) {
            if (size == rows.length) rows = java.util.Arrays.copyOf(rows, rows.length * 2);
            rows[size++] = row;
        }

        void freeze() {
            rows = java.util.Arrays.copyOf(rows, size);
        }

        int[] values() { return rows; }
    }

    static final class RenderCursor {
        private final ByteBuffer in;
        private int remaining;
        final int[] matrix = new int[12];
        int kind;
        int flags;
        int sourceX;
        int sourceZ;
        int nodeId;
        int resourceId;

        private RenderCursor(ByteBuffer in) {
            this.in = in;
            this.remaining = in.remaining() / RENDER_RECORD_SIZE;
        }

        boolean next() {
            if (remaining-- <= 0) return false;
            kind = in.get() & 0xff;
            flags = in.get() & 0xff;
            in.getShort();
            sourceX = in.getInt();
            sourceZ = in.getInt();
            nodeId = in.getInt();
            resourceId = in.getInt();
            for (int i = 0; i < 12; i++) matrix[i] = in.getInt();
            return true;
        }

        float[] matrix12() {
            float[] out = new float[12];
            for (int i = 0; i < 12; i++) out[i] = Float.intBitsToFloat(matrix[i]);
            return out;
        }

        float worldX() { return Float.intBitsToFloat(matrix[9]); }
        float worldY() { return Float.intBitsToFloat(matrix[10]); }
        float worldZ() { return Float.intBitsToFloat(matrix[11]); }
    }

    static final class VegetationCursor {
        private final ByteBuffer in;
        private int remaining;
        int sourceX;
        int sourceZ;
        int nodeId;
        int meshResourceId;
        int diffuseId;
        int color;
        int vertexCount;
        int indexCount;
        final float[] values = new float[10];

        private VegetationCursor(ByteBuffer in) {
            this.in = in;
            this.remaining = in.remaining() / VEGETATION_RECORD_SIZE;
        }

        boolean next() {
            if (remaining-- <= 0) return false;
            sourceX = in.getInt();
            sourceZ = in.getInt();
            nodeId = in.getInt();
            meshResourceId = in.getInt();
            diffuseId = in.getInt();
            color = in.getInt();
            vertexCount = in.getInt();
            indexCount = in.getInt();
            for (int i = 0; i < 10; i++) values[i] = in.getFloat();
            return true;
        }
    }

    static final class LightCursor {
        private final ByteBuffer in;
        private int remaining;
        int sourceX;
        int sourceZ;
        int nodeId;
        final float[] values = new float[10];

        private LightCursor(ByteBuffer in) {
            this.in = in;
            this.remaining = in.remaining() / LIGHT_RECORD_SIZE;
        }

        boolean next() {
            if (remaining-- <= 0) return false;
            sourceX = in.getInt();
            sourceZ = in.getInt();
            nodeId = in.getInt();
            for (int i = 0; i < 10; i++) values[i] = in.getFloat();
            return true;
        }
    }

    private static final class Builder {
        private final G3Vfs vfs;
        private final String fingerprint;
        private final Map<String, Integer> stringIds = new HashMap<>();
        private final List<String> strings = new ArrayList<>();
        private final ByteArrayOutputStream renderBytes = new ByteArrayOutputStream();
        private final ByteArrayOutputStream vegetationBytes = new ByteArrayOutputStream();
        private final ByteArrayOutputStream lightBytes = new ByteArrayOutputStream();
        private final DataOutputStream renderOut = new DataOutputStream(renderBytes);
        private final DataOutputStream vegetationOut = new DataOutputStream(vegetationBytes);
        private final DataOutputStream lightOut = new DataOutputStream(lightBytes);
        private final Map<String, String> xcmshByBase;
        private final Map<String, String> xlmshByBase;
        private final Map<String, String> sptByBase;
        private int renderRows;
        private int vegetationRows;
        private int lightRows;
        private int candidateNodes;
        private int parsedNodes;
        private long entityCount;

        Builder(G3Vfs vfs, String fingerprint) {
            this.vfs = vfs;
            this.fingerprint = fingerprint;
            this.xcmshByBase = assetsByBase(vfs, ".xcmsh");
            this.xlmshByBase = assetsByBase(vfs, ".xlmsh");
            this.sptByBase = assetsByBase(vfs, ".spt");
        }

        int renderCount() { return renderRows; }
        int vegetationCount() { return vegetationRows; }
        int lightCount() { return lightRows; }

        private static Map<String, String> assetsByBase(G3Vfs vfs, String extension) {
            Map<String, String> out = new HashMap<>();
            for (String key : vfs.assets().keySet()) {
                if (key.endsWith(extension)) out.putIfAbsent(basename(key), key);
            }
            return out;
        }

        void scanNodes() throws IOException {
            for (Map.Entry<String, G3Vfs.Asset> assetEntry : vfs.assets().entrySet()) {
                String key = assetEntry.getKey();
                if (!key.endsWith(".node")) continue;
                String filename = basename(key);
                boolean sector = filename.endsWith("_cstat.node");
                boolean dynamic = filename.endsWith("_shyb.node");
                boolean backdrop = isBackdropNode(key);
                if (!sector && !dynamic && !backdrop) continue;
                candidateNodes++;
                G3Node node;
                try {
                    node = G3Node.parse(vfs.read(assetEntry.getValue().name()));
                } catch (Exception e) {
                    System.out.println("[original] world index node parse failed " + key + ": " + e.getMessage());
                    continue;
                }
                parsedNodes++;
                int nodeId = intern(key);
                int sourceX = sectorCoordinate(filename, true);
                int sourceZ = sectorCoordinate(filename, false);
                boolean outdoor = key.contains("/sysdyn_");
                for (G3Node.Entity entity : node.entities()) {
                    entityCount++;
                    if (entity.enabled()) writeLight(entity, sourceX, sourceZ, nodeId);
                    if (!entity.enabled() || !entity.renderingEnabled()) continue;
                    if (sector) writeVegetation(node, entity, sourceX, sourceZ, nodeId);
                    String resource = entity.renderResource();
                    if (resource == null || resource.isEmpty()) continue;
                    int kind = backdrop ? backdropKind(key, resource.replace('\\', '/').toLowerCase(Locale.ROOT)) : sector ? KIND_STATIC : KIND_DYNAMIC;
                    writeRender(kind, outdoor ? FLAG_OUTDOOR_SYSDYN : 0, sourceX, sourceZ, nodeId,
                        resolveResource(resource), matrix12(entity.worldMatrix()));
                }
            }
        }

        private void writeRender(int kind, int flags, int sourceX, int sourceZ, int nodeId, String resource, float[] matrix) {
            try {
                renderOut.writeByte(kind);
                renderOut.writeByte(flags);
                renderOut.writeShort(0);
                renderOut.writeInt(sourceX);
                renderOut.writeInt(sourceZ);
                renderOut.writeInt(nodeId);
                renderOut.writeInt(intern(resource));
                for (int i = 0; i < 12; i++) renderOut.writeInt(Float.floatToRawIntBits(matrix[i]));
                renderRows++;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        private void writeVegetation(G3Node node, G3Node.Entity entity, int sourceX, int sourceZ, int nodeId) {
            G3Node.PropertySet propertySet = entity.propertySet("eCVegetation_PS");
            if (propertySet == null || propertySet.classPayload() == null) return;
            try {
                G3Vegetation vegetation = G3Vegetation.parse(propertySet.classPayload(), node.stringtable());
                Map<Integer, int[]> archetypes = new HashMap<>();
                for (G3Vegetation.Mesh mesh : vegetation.meshes()) {
                    int meshId = intern(resolveResource(mesh.meshFilePath()));
                    int diffuseId = intern(mesh.diffuseTexture());
                    archetypes.put((mesh.type() << 16) | mesh.index(), new int[] {meshId, diffuseId, mesh.vertexCount(), mesh.indices().length});
                }
                for (G3Vegetation.Placement placement : vegetation.placements()) {
                    int[] archetype = archetypes.get((placement.meshType() << 16) | placement.meshIndex());
                    if (archetype == null) continue;
                    vegetationOut.writeInt(sourceX);
                    vegetationOut.writeInt(sourceZ);
                    vegetationOut.writeInt(nodeId);
                    vegetationOut.writeInt(archetype[0]);
                    vegetationOut.writeInt(archetype[1]);
                    vegetationOut.writeInt(placement.colorArgb());
                    vegetationOut.writeInt(archetype[2]);
                    vegetationOut.writeInt(archetype[3]);
                    vegetationOut.writeFloat(placement.x());
                    vegetationOut.writeFloat(placement.y());
                    vegetationOut.writeFloat(placement.z());
                    vegetationOut.writeFloat(placement.qx());
                    vegetationOut.writeFloat(placement.qy());
                    vegetationOut.writeFloat(placement.qz());
                    vegetationOut.writeFloat(placement.qw());
                    vegetationOut.writeFloat(placement.scaleWidth());
                    vegetationOut.writeFloat(placement.scaleHeight());
                    vegetationOut.writeFloat(0f);
                    vegetationRows++;
                }
            } catch (IOException e) {
                throw new UncheckedIOException("vegetation parse/write failed in " + entity.name(), e);
            }
        }

        private void writeLight(G3Node.Entity entity, int sourceX, int sourceZ, int nodeId) throws IOException {
            G3Node.PropertySet light = entity.propertySet("eCStaticPointLight_PS");
            if (light == null) return;
            float[] color = light.colorProperty("Color", new float[] {1f, 0.8f, 0.5f});
            float range = light.floatProperty("Range", 800f);
            float[] offset = light.vectorProperty("Offset", new float[] {0f, 0f, 0f});
            lightOut.writeInt(sourceX);
            lightOut.writeInt(sourceZ);
            lightOut.writeInt(nodeId);
            lightOut.writeFloat(entity.worldX());
            lightOut.writeFloat(entity.worldY());
            lightOut.writeFloat(entity.worldZ());
            lightOut.writeFloat(offset[0]);
            lightOut.writeFloat(offset[1]);
            lightOut.writeFloat(offset[2]);
            lightOut.writeFloat(range);
            lightOut.writeFloat(color[0]);
            lightOut.writeFloat(color[1]);
            lightOut.writeFloat(color[2]);
            lightRows++;
        }

        private String resolveResource(String resource) {
            if (resource == null) return "";
            String normalized = resource.replace('\\', '/').toLowerCase(Locale.ROOT);
            String extension = null;
            if (normalized.endsWith(".xcmsh")) extension = ".xcmsh";
            else if (normalized.endsWith(".xlmsh")) extension = ".xlmsh";
            else if (normalized.endsWith(".spt")) extension = ".spt";
            if (extension == null) return normalized;
            int compiled = normalized.indexOf("_compiledmesh/");
            if (compiled >= 0) {
                String stripped = normalized.substring(compiled + "_compiledmesh/".length());
                if (vfs.contains(stripped)) return stripped;
            }
            if (vfs.contains(normalized)) return normalized;
            String base = basename(normalized);
            Map<String, String> map = switch (extension) {
                case ".xcmsh" -> xcmshByBase;
                case ".xlmsh" -> xlmshByBase;
                default -> sptByBase;
            };
            return map.getOrDefault(base, normalized);
        }

        private int intern(String value) {
            String normalized = value == null ? "" : value.replace('\\', '/').toLowerCase(Locale.ROOT);
            Integer existing = stringIds.get(normalized);
            if (existing != null) return existing;
            int id = strings.size();
            strings.add(normalized);
            stringIds.put(normalized, id);
            return id;
        }

        void write(Path file) throws IOException {
            renderOut.flush();
            vegetationOut.flush();
            lightOut.flush();
            try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(file))) {
                byte[] fingerprintBytes = fingerprint.getBytes(StandardCharsets.UTF_8);
                out.writeInt(MAGIC);
                out.writeInt(VERSION);
                out.writeInt(fingerprintBytes.length);
                out.write(fingerprintBytes);
                out.writeInt(strings.size());
                out.writeInt(renderRows);
                out.writeInt(vegetationRows);
                out.writeInt(lightRows);
                out.writeInt(candidateNodes);
                out.writeInt(parsedNodes);
                out.writeLong(entityCount);
                for (String string : strings) {
                    byte[] stringBytes = string.getBytes(StandardCharsets.UTF_8);
                    out.writeInt(stringBytes.length);
                    out.write(stringBytes);
                }
                out.write(renderBytes.toByteArray());
                out.write(vegetationBytes.toByteArray());
                out.write(lightBytes.toByteArray());
            }
        }
    }

    private static boolean isBackdropNode(String key) {
        for (String path : BACKDROP_NODES) if (key.endsWith(path)) return true;
        return false;
    }

    private static int backdropKind(String nodePath, String resource) {
        if (nodePath.endsWith("_spat.node")) return KIND_BACKDROP_OBJECT;
        if (resource.contains("world_border")) return KIND_BACKDROP_BORDER;
        if (resource.contains("oceanmesh")) return KIND_BACKDROP_OCEAN;
        if (resource.contains("landscape_water_lowpoly")) return KIND_BACKDROP_WATER;
        return KIND_BACKDROP_TERRAIN;
    }

    private static int sectorCoordinate(String filename, boolean x) {
        try {
            int xi = filename.indexOf("_x") + 2;
            int yi = filename.indexOf("y0z", xi);
            int zi = yi + 3;
            int end = filename.indexOf("_cstat", zi);
            if (end < 0) end = filename.indexOf("_shyb", zi);
            return Integer.parseInt(filename.substring(x ? xi : zi, x ? yi : end));
        } catch (Exception e) {
            return Integer.MIN_VALUE;
        }
    }

    private static String basename(String path) {
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        return slash >= 0 ? path.substring(slash + 1) : path;
    }

    private static float[] matrix12(float[] matrix) {
        float[] out = new float[12];
        if (matrix != null && matrix.length >= 16) {
            out[0] = matrix[0]; out[1] = matrix[1]; out[2] = matrix[2];
            out[3] = matrix[4]; out[4] = matrix[5]; out[5] = matrix[6];
            out[6] = matrix[8]; out[7] = matrix[9]; out[8] = matrix[10];
            out[9] = matrix[12]; out[10] = matrix[13]; out[11] = matrix[14];
        }
        return out;
    }
}
