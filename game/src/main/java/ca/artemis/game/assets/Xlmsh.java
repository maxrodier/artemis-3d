package ca.artemis.game.assets;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Read-only eCResourceMeshLoD_PS (.xlmsh) parser.
 *
 * The descriptor itself is small: its class properties carry LoDScale and the
 * aggregate bounds, while the post-class resource payload is the ordered list
 * of .xcmsh levels. Index 0 is the full-detail mesh. No mesh data is rewritten;
 * the returned names are the original resource references.
 */
public final class Xlmsh {

    private final String className;
    private final int classVersion;
    private final List<String> lodResources;
    private final float lodScale;
    private final float[] boundingBox;
    private final int endOffset;

    private Xlmsh(String className, int classVersion, List<String> lodResources,
            float lodScale, float[] boundingBox, int endOffset) {
        this.className = className;
        this.classVersion = classVersion;
        this.lodResources = Collections.unmodifiableList(lodResources);
        this.lodScale = lodScale;
        this.boundingBox = boundingBox == null ? null : boundingBox.clone();
        this.endOffset = endOffset;
    }

    public static Xlmsh parse(byte[] bytes) throws IOException {
        Reader reader = new Reader(bytes);
        if (bytes.length >= 14 && bytes[0] == 'G' && bytes[1] == 'E' && bytes[2] == 'N' && bytes[3] == 'O') {
            reader.expectAscii("GENOMFLE", "xlmsh genome magic");
            reader.skip(2);
            int deadbeefOffset = reader.s32();
            if (deadbeefOffset <= 0 || deadbeefOffset + 5 >= bytes.length) throw new IOException("invalid xlmsh stringtable offset");
            reader.setStringtable(readStringtable(bytes, deadbeefOffset + 4));
        }
        reader.expect(new byte[] {1, 0, 1, 1, 0, 1}, "xlmsh subclass identifier");
        String className = reader.entry();
        if (!"eCResourceMeshLoD_PS".equals(className)) {
            throw new IOException("expected eCResourceMeshLoD_PS, got " + className);
        }
        reader.skip(5); // factory version/root marker
        int objectVersion = reader.u16();
        reader.skip(4); // serialized size
        if (objectVersion == 1) reader.entry();
        if (objectVersion <= 0x51) reader.skip(20);

        reader.skip(2); // property class version
        int propertyCount = reader.s32();
        if (propertyCount < 0 || propertyCount > 256) throw new IOException("invalid xlmsh property count " + propertyCount);
        float lodScale = 1f;
        float[] boundingBox = null;
        for (int i = 0; i < propertyCount; i++) {
            String propertyName = reader.entry();
            reader.entry(); // property type name; the payload sizes below are self-describing
            reader.skip(2);
            int size = reader.s32();
            if (size < 0) throw new IOException("negative xlmsh property payload size");
            byte[] payload = reader.bytes(size);
            if ("LoDScale".equals(propertyName) && payload.length == 4) {
                lodScale = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getFloat();
            } else if ("BoundingBox".equals(propertyName) && payload.length == 24) {
                ByteBuffer box = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
                boundingBox = new float[6];
                for (int component = 0; component < 6; component++) boundingBox[component] = box.getFloat();
            }
        }

        int classVersion = reader.u16();
        int resourceVersion = reader.u16();
        if (resourceVersion >= 0x17) reader.skip(4); // resource byte size
        int count = reader.s32();
        if (count < 0 || count > 32) throw new IOException("invalid xlmsh lod count " + count);
        List<String> resources = new ArrayList<>(count);
        for (int i = 0; i < count; i++) resources.add(reader.entry());
        return new Xlmsh(className, classVersion, resources, lodScale, boundingBox, reader.position());
    }

    private static List<String> readStringtable(byte[] bytes, int offset) throws IOException {
        ByteBuffer table = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        table.position(offset);
        List<String> strings = new ArrayList<>();
        if (table.get() == 0) return strings;
        int count = table.getInt();
        if (count < 0 || count > 1_000_000) throw new IOException("invalid xlmsh stringtable count " + count);
        for (int i = 0; i < count; i++) {
            int length = table.getShort() & 0xffff;
            byte[] stringBytes = new byte[length];
            table.get(stringBytes);
            strings.add(new String(stringBytes, StandardCharsets.ISO_8859_1));
        }
        return strings;
    }

    public String className() { return className; }
    public int classVersion() { return classVersion; }
    public List<String> lodResources() { return lodResources; }
    public String lod0Resource() { return lodResources.isEmpty() ? null : lodResources.get(0); }
    /** Entity-authored LOD scale factor; 1 when the descriptor does not override it. */
    public float lodScale() { return lodScale; }
    /** Local aggregate bounds in Gothic centimetres: min xyz then max xyz, or null when absent. */
    public float[] boundingBox() { return boundingBox == null ? null : boundingBox.clone(); }
    public int endOffset() { return endOffset; }

    private static final class Reader {
        private final ByteBuffer buffer;
        private List<String> stringtable = Collections.emptyList();

        private Reader(byte[] bytes) {
            buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        private void setStringtable(List<String> strings) { stringtable = strings; }
        private int position() { return buffer.position(); }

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

        private void skip(int count) throws IOException {
            if (count < 0 || buffer.remaining() < count) throw new IOException("truncated xlmsh while skipping " + count + " bytes");
            buffer.position(buffer.position() + count);
        }

        private byte[] bytes(int count) throws IOException {
            if (count < 0 || buffer.remaining() < count) throw new IOException("truncated xlmsh while reading " + count + " bytes");
            byte[] out = new byte[count];
            buffer.get(out);
            return out;
        }

        private int u16() throws IOException {
            if (buffer.remaining() < 2) throw new IOException("truncated xlmsh uint16");
            return buffer.getShort() & 0xffff;
        }

        private int s32() throws IOException {
            if (buffer.remaining() < 4) throw new IOException("truncated xlmsh int32");
            return buffer.getInt();
        }

        private String entry() throws IOException {
            int value = u16();
            if (!stringtable.isEmpty()) {
                if (value >= stringtable.size()) throw new IOException("xlmsh stringtable index outside table: " + value);
                return stringtable.get(value);
            }
            if (value > 4096 || buffer.remaining() < value) throw new IOException("invalid xlmsh string length " + value);
            byte[] stringBytes = new byte[value];
            buffer.get(stringBytes);
            return new String(stringBytes, StandardCharsets.ISO_8859_1);
        }
    }
}
