package ca.artemis.game.assets;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Read-only parser for Gothic 3 eCResourceMeshComplex_PS .xcmsh files.
 *
 * Vertex and index values are decoded from the original serialization into
 * plain Java arrays for Vulkan upload. No geometry is welded, optimized,
 * regenerated or reordered.
 */
public final class Xcmsh {

    private static final int STREAM_FACE = 0;
    private static final int STREAM_POSITION = 1;
    private static final int STREAM_NORMAL = 3;
    private static final int STREAM_DIFFUSE = 4;
    private static final int STREAM_TEXCOORD = 12;

    public static final class StreamArray {
        private final int type;
        private final int count;
        private final int components;
        private final boolean integer;
        private final float[] floats;
        private final int[] ints;

        private StreamArray(int type, int count, int components, boolean integer, float[] floats, int[] ints) {
            this.type = type;
            this.count = count;
            this.components = components;
            this.integer = integer;
            this.floats = floats;
            this.ints = ints;
        }

        public int type() { return type; }
        public int count() { return count; }
        public int components() { return components; }
        public boolean integer() { return integer; }
        public float[] floats() { return floats; }
        public int[] ints() { return ints; }
    }

    public static final class MeshElement {
        private final int version;
        private final int fvf;
        private final float[] boundingBox;
        private final String materialName;
        private final List<StreamArray> streams;

        private MeshElement(int version, int fvf, float[] boundingBox, String materialName, List<StreamArray> streams) {
            this.version = version;
            this.fvf = fvf;
            this.boundingBox = boundingBox;
            this.materialName = materialName;
            this.streams = Collections.unmodifiableList(streams);
        }

        public int version() { return version; }
        public int fvf() { return fvf; }
        /** min x,y,z followed by max x,y,z. */
        public float[] boundingBox() { return boundingBox.clone(); }
        public String materialName() { return materialName; }
        public List<StreamArray> streams() { return streams; }

        public StreamArray stream(int type) {
            for (StreamArray stream : streams) if (stream.type() == type) return stream;
            return null;
        }

        public float[] positions() {
            StreamArray stream = stream(STREAM_POSITION);
            return stream == null ? null : stream.floats();
        }

        public float[] normals() {
            StreamArray stream = stream(STREAM_NORMAL);
            return stream == null ? null : stream.floats();
        }

        public float[] texCoords() {
            StreamArray stream = stream(STREAM_TEXCOORD);
            return stream == null ? null : stream.floats();
        }

        public int[] diffuseColors() {
            StreamArray stream = stream(STREAM_DIFFUSE);
            return stream == null ? null : stream.ints();
        }

        public int[] indices() {
            StreamArray stream = stream(STREAM_FACE);
            return stream == null ? null : stream.ints();
        }

        public int vertexCount() {
            StreamArray stream = stream(STREAM_POSITION);
            return stream == null ? 0 : stream.count();
        }

        public int triangleCount() {
            int[] indices = indices();
            return indices == null ? 0 : indices.length / 3;
        }
    }

    private final String className;
    private final int classVersion;
    private final float resourcePriority;
    private final List<MeshElement> elements;
    private final int endOffset;

    private Xcmsh(String className, int classVersion, float resourcePriority, List<MeshElement> elements, int endOffset) {
        this.className = className;
        this.classVersion = classVersion;
        this.resourcePriority = resourcePriority;
        this.elements = Collections.unmodifiableList(elements);
        this.endOffset = endOffset;
    }

    public static Xcmsh parse(byte[] bytes) throws IOException {
        Reader reader = new Reader(bytes);
        if (bytes.length >= 14 && bytes[0] == 'G' && bytes[1] == 'E' && bytes[2] == 'N' && bytes[3] == 'O') {
            reader.expectAscii("GENOMFLE", "xcmsh genome magic");
            reader.skip(2);
            int deadbeefOffset = reader.s32();
            if (deadbeefOffset <= 0 || deadbeefOffset + 5 >= bytes.length) throw new IOException("invalid xcmsh stringtable offset");
            reader.setStringtable(readStringtable(bytes, deadbeefOffset + 4));
        }
        reader.expect(new byte[] {1, 0, 1, 1, 0, 1}, "xcmsh subclass identifier");
        String className = reader.entry();
        if (!"eCResourceMeshComplex_PS".equals(className)) {
            throw new IOException("expected eCResourceMeshComplex_PS, got " + className);
        }
        reader.skip(5); // bCPropertyObjectFactory version/root marker

        int objectVersion = reader.u16();
        reader.skip(4); // dead-code size; the exact class bytes are parsed below
        if (objectVersion == 1) reader.entry(); // resource name
        if (objectVersion <= 0x51) reader.skip(20); // GUID

        reader.skip(2); // property class version
        int propertyCount = reader.s32();
        for (int i = 0; i < propertyCount; i++) {
            reader.entry(); // property name
            reader.entry(); // property type
            reader.skip(2); // property serialization version
            int size = reader.s32();
            if (size < 0) throw new IOException("negative property payload size");
            reader.skip(size);
        }

        int classVersion = reader.u16();
        int resourceVersion = reader.u16();
        if (resourceVersion >= 0x17) reader.skip(4); // resource byte size
        if (resourceVersion < 0x1e && reader.u16() > 1) reader.skip(1);
        if (classVersion < 0x22) throw new IOException("old xcmsh class version " + classVersion + " is unsupported");

        float resourcePriority = reader.f32();
        int elementCount = reader.s32();
        if (elementCount < 0 || elementCount > 1024) throw new IOException("invalid xcmsh mesh element count " + elementCount);
        List<MeshElement> elements = new ArrayList<>(elementCount);
        for (int i = 0; i < elementCount; i++) elements.add(readMeshElement(reader));
        return new Xcmsh(className, classVersion, resourcePriority, elements, reader.position());
    }

    private static MeshElement readMeshElement(Reader reader) throws IOException {
        int version = reader.u16();
        int fvf = reader.s32();
        float[] box = new float[6];
        for (int i = 0; i < 6; i++) box[i] = reader.f32();
        reader.skip(4); // serialized element byte size
        String materialName = reader.entry();

        int streamCount = reader.s32();
        if (streamCount < 0 || streamCount > 128) throw new IOException("invalid vertex stream count " + streamCount);
        List<StreamArray> streams = new ArrayList<>(streamCount);
        for (int i = 0; i < streamCount; i++) streams.add(readStream(reader));

        if (version >= 3) {
            reader.skip(1);
            reader.skip(reader.s32() * 4);
            reader.skip(1);
            reader.skip(reader.s32() * 4);
        }
        if (version >= 2) {
            reader.skip(1);
            int groupCount = reader.s32();
            if (groupCount < 0 || groupCount > 4096) throw new IOException("invalid lightmap UV group count " + groupCount);
            for (int i = 0; i < groupCount; i++) {
                reader.skip(1);
                reader.skip(reader.s32() * 4);
                reader.skip(1);
                reader.skip(reader.s32() * 4);
                reader.skip(12 + 64 + 8);
            }
        }
        if (version >= 4) {
            reader.skip(reader.s32() * 24);
            reader.skip(1);
            reader.skip(reader.s32() * 4);
        }
        return new MeshElement(version, fvf, box, materialName, streams);
    }

    private static StreamArray readStream(Reader reader) throws IOException {
        int type = reader.s32();
        reader.skip(2); // stream serialization marker, always 1 in Gothic 3 meshes
        reader.skip(1); // bTArray list prefix byte
        int count = reader.s32();
        if (count < 0 || count > 16_000_000) throw new IOException("invalid vertex stream element count " + count);
        int components = streamComponents(type);
        boolean integer = streamIsInteger(type);
        if (integer) {
            int[] values = new int[count];
            for (int i = 0; i < count; i++) values[i] = reader.s32();
            return new StreamArray(type, count, components, true, null, values);
        }
        float[] values = new float[count * components];
        for (int i = 0; i < values.length; i++) values[i] = reader.f32();
        return new StreamArray(type, count, components, false, values, null);
    }

    private static boolean streamIsInteger(int type) {
        return type == STREAM_FACE || type == STREAM_DIFFUSE || type == 5;
    }

    private static int streamComponents(int type) throws IOException {
        if (type == STREAM_FACE || type == STREAM_DIFFUSE || type == 5 || type == 6 || (type >= 7 && type <= 11)) return 1;
        if (type == 1 || type == 3) return 3;
        if (type == 2) return 4;
        if (type == STREAM_TEXCOORD || type == 73) return 2;
        if (type == 72) return 3;
        if (type >= 13 && type <= 72) {
            switch ((type - 13) % 3) {
                case 0: return 3;
                case 1: return 4;
                default: return 2;
            }
        }
        throw new IOException("unknown vertex stream type " + type);
    }

    public String className() { return className; }
    public int classVersion() { return classVersion; }
    public float resourcePriority() { return resourcePriority; }
    public List<MeshElement> elements() { return elements; }
    public int endOffset() { return endOffset; }

    public int vertexCount() {
        int count = 0;
        for (MeshElement element : elements) count += element.vertexCount();
        return count;
    }

    public int triangleCount() {
        int count = 0;
        for (MeshElement element : elements) count += element.triangleCount();
        return count;
    }

    private static java.util.List<String> readStringtable(byte[] bytes, int offset) throws IOException {
        java.util.List<String> strings = new ArrayList<>();
        ByteBuffer table = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        table.position(offset);
        if (table.get() == 0) return strings;
        int count = table.getInt();
        if (count < 0 || count > 1_000_000) throw new IOException("invalid xcmsh stringtable count " + count);
        for (int i = 0; i < count; i++) {
            int length = table.getShort() & 0xffff;
            byte[] stringBytes = new byte[length];
            table.get(stringBytes);
            strings.add(new String(stringBytes, StandardCharsets.ISO_8859_1));
        }
        return strings;
    }

    private static final class Reader {
        private final ByteBuffer buffer;
        private java.util.List<String> stringtable = Collections.emptyList();

        private Reader(byte[] bytes) {
            buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        private int position() { return buffer.position(); }
        private void setStringtable(java.util.List<String> strings) { stringtable = strings; }

        private void expectAscii(String expected, String what) throws IOException {
            for (byte expectedByte : expected.getBytes(StandardCharsets.US_ASCII)) {
                if (!buffer.hasRemaining() || buffer.get() != expectedByte) throw new IOException("invalid " + what);
            }
        }

        private void expect(byte[] expected, String what) throws IOException {
            for (byte expectedByte : expected) {
                if (!buffer.hasRemaining() || buffer.get() != expectedByte) throw new IOException("invalid " + what);
            }
        }

        private void skip(int bytes) throws IOException {
            if (bytes < 0 || buffer.remaining() < bytes) throw new IOException("truncated xcmsh while skipping " + bytes + " bytes");
            buffer.position(buffer.position() + bytes);
        }

        private int u16() throws IOException {
            if (buffer.remaining() < 2) throw new IOException("truncated xcmsh uint16");
            return buffer.getShort() & 0xffff;
        }

        private int s32() throws IOException {
            if (buffer.remaining() < 4) throw new IOException("truncated xcmsh int32");
            return buffer.getInt();
        }

        private float f32() throws IOException {
            if (buffer.remaining() < 4) throw new IOException("truncated xcmsh float");
            return buffer.getFloat();
        }

        private String entry() throws IOException {
            int value = u16();
            if (!stringtable.isEmpty()) {
                if (value >= stringtable.size()) throw new IOException("xcmsh stringtable index outside table: " + value);
                return stringtable.get(value);
            }
            int length = value;
            if (length < 0 || length > 4096 || buffer.remaining() < length) throw new IOException("invalid xcmsh string length " + length);
            byte[] bytes = new byte[length];
            buffer.get(bytes);
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }
}
