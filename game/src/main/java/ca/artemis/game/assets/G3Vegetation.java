package ca.artemis.game.assets;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Parser for the class-specific payload of eCVegetation_PS.
 *
 * Gothic vegetation is painted into sector nodes rather than placed as normal
 * entities. The property class embeds a small set of archetype meshes and a
 * spatial grid of placements. This parser exposes those original vertex/index
 * arrays and transforms directly; nothing is rebaked or regenerated.
 */
public final class G3Vegetation {

    public static final class Mesh {
        private final int type;
        private final int index;
        private final String diffuseTexture;
        private final String meshFilePath;
        private final float[] positions;
        private final float[] normals;
        private final float[] uvs;
        private final int[] indices;
        private final float[] bounds;

        private Mesh(int type, int index, String diffuseTexture, String meshFilePath, float[] positions, float[] normals,
                float[] uvs, int[] indices, float[] bounds) {
            this.type = type;
            this.index = index;
            this.diffuseTexture = diffuseTexture;
            this.meshFilePath = meshFilePath;
            this.positions = positions;
            this.normals = normals;
            this.uvs = uvs;
            this.indices = indices;
            this.bounds = bounds;
        }

        public int type() { return type; }
        public int index() { return index; }
        public String diffuseTexture() { return diffuseTexture; }
        /** Original source mesh path recorded in the embedded vegetation archetype, when present. */
        public String meshFilePath() { return meshFilePath; }
        /** xyz cm, original Gothic mesh-local coordinates. */
        public float[] positions() { return positions; }
        public float[] normals() { return normals; }
        public float[] uvs() { return uvs; }
        public int[] indices() { return indices; }
        /** min xyz followed by max xyz. */
        public float[] bounds() { return bounds.clone(); }
        public int vertexCount() { return positions.length / 3; }
    }

    public static final class Placement {
        private final int meshType;
        private final int meshIndex;
        private final float x, y, z;
        private final float qx, qy, qz, qw;
        private final float scaleWidth;
        private final float scaleHeight;
        private final int colorArgb;

        private Placement(int meshType, int meshIndex, float x, float y, float z,
                float qx, float qy, float qz, float qw, float scaleWidth, float scaleHeight, int colorArgb) {
            this.meshType = meshType;
            this.meshIndex = meshIndex;
            this.x = x;
            this.y = y;
            this.z = z;
            this.qx = qx;
            this.qy = qy;
            this.qz = qz;
            this.qw = qw;
            this.scaleWidth = scaleWidth;
            this.scaleHeight = scaleHeight;
            this.colorArgb = colorArgb;
        }

        public int meshType() { return meshType; }
        public int meshIndex() { return meshIndex; }
        /** Placement positions are original world-space centimeters. */
        public float x() { return x; }
        public float y() { return y; }
        public float z() { return z; }
        public float qx() { return qx; }
        public float qy() { return qy; }
        public float qz() { return qz; }
        public float qw() { return qw; }
        public float scaleWidth() { return scaleWidth; }
        public float scaleHeight() { return scaleHeight; }
        /**
         * Serialized little-endian BGRA payload. Read as a little-endian integer this
         * has the conventional ARGB bit layout: alpha in bits 24-31, red in 16-23,
         * green in 8-15, and blue in 0-7.
         */
        public int colorArgb() { return colorArgb; }
        public float colorRed() { return ((colorArgb >>> 16) & 0xff) / 255f; }
        public float colorGreen() { return ((colorArgb >>> 8) & 0xff) / 255f; }
        public float colorBlue() { return (colorArgb & 0xff) / 255f; }
    }

    private final List<Mesh> meshes;
    private final List<Placement> placements;
    private final int endOffset;

    private G3Vegetation(List<Mesh> meshes, List<Placement> placements, int endOffset) {
        this.meshes = Collections.unmodifiableList(meshes);
        this.placements = Collections.unmodifiableList(placements);
        this.endOffset = endOffset;
    }

    public static G3Vegetation parse(byte[] payload, List<String> stringtable) throws IOException {
        Reader reader = new Reader(payload, stringtable);

        if (reader.bool()) {
            int typeCount = reader.s32();
            if (typeCount < 0 || typeCount > 1024) throw new IOException("invalid vegetation type count " + typeCount);
            for (int i = 0; i < typeCount; i++) {
                reader.u16(); // type id
                reader.entry(); // type name; not needed for rendering
            }
        }

        reader.s32(); // dense mesh-count upper bound, not the serialized subclass count
        int meshCount = reader.s32();
        if (meshCount < 0 || meshCount > 512) throw new IOException("invalid vegetation mesh count " + meshCount);
        List<Mesh> meshes = new ArrayList<>(meshCount);
        for (int i = 0; i < meshCount; i++) meshes.add(readMesh(reader));

        int gridVersion = reader.u16();
        if (gridVersion != 2) throw new IOException("unsupported vegetation grid version " + gridVersion);
        reader.f32(); // node dimension
        reader.skip(16); // integer grid rect
        int nodeCount = reader.s32();
        if (nodeCount < 0 || nodeCount > 1_000_000) throw new IOException("invalid vegetation grid node count " + nodeCount);
        List<Placement> placements = new ArrayList<>();
        for (int n = 0; n < nodeCount; n++) {
            reader.s32(); // virtual node index
            int nodeVersion = reader.u16();
            if (nodeVersion != 1) throw new IOException("unsupported vegetation grid node version " + nodeVersion);
            reader.skip(24); // node bounds
            int entryCount = reader.s32();
            if (entryCount < 0 || entryCount > 1_000_000) throw new IOException("invalid vegetation entry count " + entryCount);
            for (int i = 0; i < entryCount; i++) {
                int meshType = reader.u16();
                int meshIndex = reader.u16();
                float x = reader.f32(), y = reader.f32(), z = reader.f32();
                float qx = reader.f32(), qy = reader.f32(), qz = reader.f32(), qw = reader.f32();
                float scaleWidth = reader.f32();
                float scaleHeight = reader.f32();
                int color = reader.s32();
                placements.add(new Placement(meshType, meshIndex, x, y, z, qx, qy, qz, qw, scaleWidth, scaleHeight, color));
            }
        }
        reader.skip(24); // outer bounds
        return new G3Vegetation(meshes, placements, reader.position());
    }

    private static Mesh readMesh(Reader reader) throws IOException {
        reader.expect(new byte[] {1, 0, 1, 1, 0, 1}, "vegetation mesh subclass identifier");
        String className = reader.entry();
        if (!"eCVegetation_Mesh".equals(className)) throw new IOException("expected eCVegetation_Mesh, got " + className);
        reader.skip(5); // factory marker
        int objectVersion = reader.u16();
        int size = reader.s32();
        if (size < 0) throw new IOException("negative vegetation mesh object size");
        int objectEnd = reader.position() + size;
        if (objectEnd > reader.size()) throw new IOException("vegetation mesh object outside payload");
        if (objectVersion == 1) reader.entry();
        if (objectVersion <= 0x51) reader.skip(20);

        reader.skip(2); // property class version
        int propertyCount = reader.s32();
        if (propertyCount < 0 || propertyCount > 256) throw new IOException("invalid vegetation mesh property count " + propertyCount);
        String meshFilePath = null;
        for (int i = 0; i < propertyCount; i++) {
            String propertyName = reader.entry();
            reader.entry(); // property type
            reader.skip(2);
            int payloadSize = reader.s32();
            if (payloadSize < 0) throw new IOException("negative vegetation mesh property size");
            int payloadEnd = reader.position() + payloadSize;
            if (payloadEnd > reader.size()) throw new IOException("vegetation mesh property outside payload");
            if ("MeshFilePath".equals(propertyName) && payloadSize >= 2) meshFilePath = reader.entry();
            reader.seek(payloadEnd);
        }
        reader.u16(); // mesh class version

        int meshType = reader.u16();
        int meshIndex = reader.u16();
        reader.skip(8); // FILETIME timestamp
        String diffuseTexture = reader.entry();
        float[] bounds = reader.floats(6);
        float[] positions = prefixedVectorList(reader, 3);
        float[] normals = prefixedVectorList(reader, 3);
        float[] uvs = prefixedVectorList(reader, 2);
        int[] indices = prefixedIntList(reader);
        reader.seek(objectEnd); // tolerate trailing serialization-compatible padding
        return new Mesh(meshType, meshIndex, diffuseTexture, meshFilePath, positions, normals, uvs, indices, bounds);
    }

    private static float[] prefixedVectorList(Reader reader, int components) throws IOException {
        reader.skip(1); // bTArray serialization marker
        int count = reader.s32();
        if (count < 0 || count > 4_000_000) throw new IOException("invalid vegetation vector count " + count);
        return reader.floats(count * components);
    }

    private static int[] prefixedIntList(Reader reader) throws IOException {
        reader.skip(1); // bTArray serialization marker
        int count = reader.s32();
        if (count < 0 || count > 8_000_000) throw new IOException("invalid vegetation index count " + count);
        int[] values = new int[count];
        for (int i = 0; i < count; i++) values[i] = reader.s32();
        return values;
    }

    public List<Mesh> meshes() { return meshes; }
    public List<Placement> placements() { return placements; }
    public int endOffset() { return endOffset; }

    public Mesh mesh(int type, int index) {
        for (Mesh mesh : meshes) if (mesh.type() == type && mesh.index() == index) return mesh;
        return null;
    }

    private static final class Reader {
        private final ByteBuffer buffer;
        private final List<String> stringtable;

        private Reader(byte[] bytes, List<String> stringtable) {
            buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            this.stringtable = stringtable == null ? Collections.emptyList() : stringtable;
        }

        private int position() { return buffer.position(); }
        private int size() { return buffer.capacity(); }
        private void seek(int position) throws IOException {
            if (position < 0 || position > buffer.capacity()) throw new IOException("seek outside vegetation payload: " + position);
            buffer.position(position);
        }
        private void expect(byte[] expected, String what) throws IOException {
            for (byte expectedByte : expected) {
                if (!buffer.hasRemaining() || buffer.get() != expectedByte) throw new IOException("invalid " + what);
            }
        }
        private void skip(int count) throws IOException {
            if (count < 0 || buffer.remaining() < count) throw new IOException("truncated vegetation payload while skipping " + count);
            buffer.position(buffer.position() + count);
        }
        private boolean bool() throws IOException {
            if (!buffer.hasRemaining()) throw new IOException("truncated vegetation bool");
            return buffer.get() != 0;
        }
        private int u16() throws IOException {
            if (buffer.remaining() < 2) throw new IOException("truncated vegetation uint16");
            return buffer.getShort() & 0xffff;
        }
        private int s32() throws IOException {
            if (buffer.remaining() < 4) throw new IOException("truncated vegetation int32");
            return buffer.getInt();
        }
        private float f32() throws IOException {
            if (buffer.remaining() < 4) throw new IOException("truncated vegetation float");
            return buffer.getFloat();
        }
        private float[] floats(int count) throws IOException {
            float[] values = new float[count];
            for (int i = 0; i < count; i++) values[i] = f32();
            return values;
        }
        private String entry() throws IOException {
            int value = u16();
            if (!stringtable.isEmpty()) {
                if (value >= stringtable.size()) throw new IOException("vegetation stringtable index outside table: " + value);
                return stringtable.get(value);
            }
            if (value > 4096 || buffer.remaining() < value) throw new IOException("invalid vegetation string length " + value);
            byte[] bytes = new byte[value];
            buffer.get(bytes);
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }
}
