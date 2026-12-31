package ca.artemis.game.assets;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Read-only Gothic 3 .node archive parser.
 *
 * It preserves the original entity transforms and extracts visual-mesh resource
 * references from the serialized property sets. Class payloads that are not
 * needed by the renderer are skipped using their serialized sizes rather than
 * being decoded or rewritten.
 */
public final class G3Node {

    public static final class Property {
        private final String name;
        private final String type;
        private final int payloadOffset;
        private final int payloadSize;
        private final String stringValue;
        private final byte[] payload;

        private Property(String name, String type, int payloadOffset, int payloadSize, String stringValue, byte[] payload) {
            this.name = name;
            this.type = type;
            this.payloadOffset = payloadOffset;
            this.payloadSize = payloadSize;
            this.stringValue = stringValue;
            this.payload = payload;
        }

        public String name() { return name; }
        public String type() { return type; }
        public int payloadOffset() { return payloadOffset; }
        public int payloadSize() { return payloadSize; }
        /** Decoded value for string-like properties; null for other payloads. */
        public String stringValue() { return stringValue; }
        /** Raw little-endian payload for small scalar/value properties. */
        public byte[] payload() { return payload == null ? null : payload.clone(); }

        public float floatValue() {
            requirePayload(4);
            return ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getFloat();
        }

        public boolean booleanValue() {
            requirePayload(1);
            return payload[0] != 0;
        }

        /** Gothic bCVector payload: three little-endian float32 values. */
        public float[] vectorValue() {
            requirePayload(12);
            ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
            return new float[] {buffer.getFloat(), buffer.getFloat(), buffer.getFloat()};
        }

        /** Gothic bCFloatColor payload: a serialized vtable integer followed by RGB float32 values. */
        public float[] colorValue() {
            requirePayload(16);
            ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
            buffer.getInt(); // serialized vtable/token, not color data
            return new float[] {buffer.getFloat(), buffer.getFloat(), buffer.getFloat()};
        }

        private void requirePayload(int expectedSize) {
            if (payload == null || payload.length != expectedSize) {
                throw new IllegalStateException("property " + name + " has no " + expectedSize + "-byte payload");
            }
        }
    }

    public static final class PropertySet {
        private final String className;
        private final int classVersion;
        private final List<Property> properties;
        private final byte[] classPayload;

        private PropertySet(String className, int classVersion, List<Property> properties, byte[] classPayload) {
            this.className = className;
            this.classVersion = classVersion;
            this.properties = Collections.unmodifiableList(properties);
            this.classPayload = classPayload;
        }

        public String className() { return className; }
        public int classVersion() { return classVersion; }
        public List<Property> properties() { return properties; }
        /** Serialized class-specific bytes after the class version, retained only for renderer-relevant large classes. */
        public byte[] classPayload() { return classPayload == null ? null : classPayload.clone(); }

        public Property property(String name) {
            for (Property property : properties) if (property.name().equals(name)) return property;
            return null;
        }

        public String stringProperty(String name) {
            Property property = property(name);
            return property == null ? null : property.stringValue();
        }

        public float floatProperty(String name, float fallback) {
            Property property = property(name);
            if (property == null || property.payload() == null) return fallback;
            return property.floatValue();
        }

        public float[] vectorProperty(String name, float[] fallback) {
            Property property = property(name);
            if (property == null || property.payload() == null) return fallback;
            return property.vectorValue();
        }

        public float[] colorProperty(String name, float[] fallback) {
            Property property = property(name);
            if (property == null || property.payload() == null) return fallback;
            return property.colorValue();
        }
    }

    public static final class Entity {
        private final String name;
        private final float[] worldMatrix;
        private final float[] localMatrix;
        private final float renderAlpha;
        private final float uniformScaling;
        private final boolean enabled;
        private final boolean renderingEnabled;
        private final String creatorGuid;
        private final boolean creatorPatchDisabled;
        private final List<PropertySet> propertySets;

        private Entity(String name, float[] worldMatrix, float[] localMatrix, float renderAlpha, float uniformScaling,
                boolean enabled, boolean renderingEnabled, String creatorGuid, boolean creatorPatchDisabled,
                List<PropertySet> propertySets) {
            this.name = name;
            this.worldMatrix = worldMatrix;
            this.localMatrix = localMatrix;
            this.renderAlpha = renderAlpha;
            this.uniformScaling = uniformScaling;
            this.enabled = enabled;
            this.renderingEnabled = renderingEnabled;
            this.creatorGuid = creatorGuid;
            this.creatorPatchDisabled = creatorPatchDisabled;
            this.propertySets = Collections.unmodifiableList(propertySets);
        }

        public String name() { return name; }
        /** Original bCMatrix rows: x/y/z axis vec4 followed by translation vec4. */
        public float[] worldMatrix() { return worldMatrix.clone(); }
        public float[] localMatrix() { return localMatrix.clone(); }
        public float worldX() { return worldMatrix[12]; }
        public float worldY() { return worldMatrix[13]; }
        public float worldZ() { return worldMatrix[14]; }
        public float renderAlpha() { return renderAlpha; }
        public float uniformScaling() { return uniformScaling; }
        public boolean enabled() { return enabled; }
        public boolean renderingEnabled() { return renderingEnabled; }
        /** Persistent creator-template GUID as 20 lowercase hex bytes, or null. */
        public String creatorGuid() { return creatorGuid; }
        public boolean creatorPatchDisabled() { return creatorPatchDisabled; }
        public List<PropertySet> propertySets() { return propertySets; }

        public PropertySet propertySet(String className) {
            for (PropertySet set : propertySets) if (set.className().equals(className)) return set;
            return null;
        }

        public String meshResource() {
            for (PropertySet set : propertySets) {
                if (!set.className().startsWith("eCVisualMesh")) continue;
                String resource = set.stringProperty("ResourceFileName");
                if (resource == null) resource = set.stringProperty("ResourceFilePath");
                if (resource != null && !resource.isEmpty()) return resource;
            }
            return null;
        }

        public String speedTreeResource() {
            PropertySet set = propertySet("eCSpeedTree_PS");
            if (set == null) return null;
            String resource = set.stringProperty("ResourceFilePath");
            return resource == null || resource.isEmpty() ? null : resource;
        }

        /** Mesh or vegetation resource that produces renderable geometry. */
        public String renderResource() {
            String resource = meshResource();
            return resource != null ? resource : speedTreeResource();
        }
    }

    private final int version;
    private final List<String> stringtable;
    private final List<Entity> entities;
    private final int endOffset;

    private G3Node(int version, List<String> stringtable, List<Entity> entities, int endOffset) {
        this.version = version;
        this.stringtable = Collections.unmodifiableList(stringtable);
        this.entities = Collections.unmodifiableList(entities);
        this.endOffset = endOffset;
    }

    public static G3Node parse(byte[] bytes) throws IOException {
        if (bytes.length >= 8 && bytes[0] == 'G' && bytes[1] == 'E' && bytes[2] == 'N' && bytes[3] == 'O') {
            return parseGenomeNode(bytes);
        }
        return parseCompiledNode(bytes);
    }

    private static G3Node parseGenomeNode(byte[] bytes) throws IOException {
        Reader reader = new Reader(bytes);
        reader.expectAscii("GENOMFLE", "node magic");
        reader.skip(2);
        int deadbeefOffset = reader.s32();
        if (deadbeefOffset <= 0 || deadbeefOffset + 5 >= bytes.length) throw new IOException("invalid node stringtable offset");
        List<String> stringtable = readStringtable(bytes, deadbeefOffset + 4);
        reader.setStringtable(stringtable);
        return parseEntityArchive(reader, false);
    }

    /**
     * Compiled spatial-grid .node files have no GENOMFLE wrapper. They start
     * with a u16 container version, an active flag, a u16 stringtable version,
     * a u32 string count and that many u16-length-prefixed strings. The entity
     * archive then uses normal u16 stringtable indices.
     */
    private static G3Node parseCompiledNode(byte[] bytes) throws IOException {
        Reader reader = new Reader(bytes);
        int containerVersion = reader.u16();
        if (containerVersion != 0x48) throw new IOException("unsupported compiled node container version " + containerVersion);
        boolean stringtableActive = reader.bool();
        if (!stringtableActive) throw new IOException("compiled node without stringtable");
        reader.skip(2); // stringtable serialization version
        int count = reader.s32();
        if (count < 0 || count > 1_000_000) throw new IOException("invalid compiled node stringtable count " + count);
        List<String> stringtable = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int length = reader.u16();
            if (length > 4096) throw new IOException("invalid compiled node string length " + length);
            byte[] stringBytes = new byte[length];
            reader.readBytes(stringBytes);
            stringtable.add(new String(stringBytes, StandardCharsets.ISO_8859_1));
        }
        reader.skip(2); // stringtable checksum/terminator
        reader.setStringtable(stringtable);
        return parseEntityArchive(reader, true);
    }

    private static G3Node parseEntityArchive(Reader reader, boolean templateClasses) throws IOException {
        int version = reader.u16();
        int entityCount = reader.s32();
        if (entityCount < 0 || entityCount > 1_000_000) throw new IOException("invalid node entity count " + entityCount);
        List<Entity> entities = new ArrayList<>(entityCount);
        for (int i = 0; i < entityCount; i++) entities.add(readEntity(reader, templateClasses));

        // Serialized child links. World matrices are already stored per entity, so
        // the renderer does not need to reconstruct the hierarchy to place props.
        int parent = reader.s32();
        while (parent != -1) {
            reader.s32();
            parent = reader.s32();
        }
        reader.s32(); // trailing child sentinel written beside the parent sentinel
        return new G3Node(version, reader.stringtable(), entities, reader.position());
    }

    private static List<String> readStringtable(byte[] bytes, int offset) throws IOException {
        Reader table = new Reader(bytes);
        table.seek(offset);
        boolean active = table.bool();
        List<String> strings = new ArrayList<>();
        if (!active) return strings;
        int count = table.s32();
        if (count < 0 || count > 1_000_000) throw new IOException("invalid node stringtable count " + count);
        for (int i = 0; i < count; i++) {
            int length = table.u16();
            if (length > 4096 || table.remaining() < length) throw new IOException("invalid node stringtable entry length " + length);
            byte[] stringBytes = new byte[length];
            table.readBytes(stringBytes);
            strings.add(new String(stringBytes, StandardCharsets.ISO_8859_1));
        }
        return strings;
    }

    private static Entity readEntity(Reader reader, boolean templateClasses) throws IOException {
        boolean outerHasCreator = reader.bool();
        boolean disablePatchWithTemplate = reader.bool();

        int spatialVersion = reader.u16();
        if (spatialVersion != 0x23) throw new IOException("unsupported spatial entity version " + spatialVersion);
        boolean hasCreator = reader.bool();
        String creatorGuid = hasCreator ? reader.hex(20) : null;
        reader.skip(24); // visual world node boundary
        reader.skip(60); // visual world node oriented boundary

        int entityVersion = reader.u16();
        if (entityVersion != 0x53 && entityVersion != 0x3f) throw new IOException("unsupported entity version " + entityVersion);
        reader.skip(2);
        reader.skip(20); // entity GUID
        boolean enabled = reader.bool();
        boolean renderingEnabled = reader.bool();
        reader.bool(); // processing disabled
        reader.bool(); // deactivation enabled
        reader.bool(); // archive flag
        reader.bool(); // pickable
        reader.bool(); // collision enabled
        if (entityVersion == 0x3f) reader.bool(); // compiled spatial entities carry one additional legacy flag
        float renderAlpha = reader.f32();
        reader.skip(2); // insert type
        reader.skip(1); // last render priority
        reader.bool(); // locked
        reader.bool(); // special depth texture pass
        reader.bool(); // static-compilation flag
        String name = reader.entry();

        float[] worldMatrix = reader.floats(16);
        float[] localMatrix = reader.floats(16);
        reader.skip(24 * 3); // world tree, local node and world node boundaries
        reader.skip(16 * 2); // world tree and world node spheres
        reader.skip(4); // visual LOD factor
        reader.bool(); // derived-template flag
        reader.skip(4); // object cull factor
        reader.skip(4); // data changed timestamp
        float uniformScaling = reader.f32();
        reader.bool(); // ranged object culling
        reader.bool(); // processing range-out fading

        int classCount = reader.s32();
        if (classCount < 0 || classCount > 256) throw new IOException("invalid entity property-set count " + classCount);
        List<PropertySet> sets = new ArrayList<>(classCount);
        for (int i = 0; i < classCount; i++) sets.add(readPropertySet(reader, templateClasses));

        if (outerHasCreator && !disablePatchWithTemplate) reader.skip(20); // duplicate creator property id
        return new Entity(name, worldMatrix, localMatrix, renderAlpha, uniformScaling, enabled, renderingEnabled,
            creatorGuid, disablePatchWithTemplate, sets);
    }

    private static PropertySet readPropertySet(Reader reader, boolean templateClasses) throws IOException {
        reader.skip(2); // outer class version
        String preType = null;
        if (templateClasses) {
            reader.skip(4); // serialized pre-size
            preType = reader.entry();
        }
        reader.expect(new byte[] {1, 0, 1, 1, 0, 1}, "property-set subclass identifier");
        String className = reader.entry();
        if (preType != null && !preType.equals(className)) throw new IOException("template property type mismatch: " + preType + " != " + className);
        reader.skip(5); // property object factory marker

        int objectVersion = reader.u16();
        int size = reader.s32();
        if (size < 0) throw new IOException("negative property object size");
        int objectEnd = reader.position() + size;
        if (objectVersion == 1) reader.entry();
        if (objectVersion <= 0x51) reader.skip(20);
        reader.skip(2); // property class version
        int propertyCount = reader.s32();
        if (propertyCount < 0 || propertyCount > 1024) throw new IOException("invalid property count " + propertyCount);
        List<Property> properties = new ArrayList<>(propertyCount);
        for (int i = 0; i < propertyCount; i++) {
            String propertyName = reader.entry();
            String propertyType = reader.entry();
            reader.skip(2); // property serialization version
            int payloadSize = reader.s32();
            if (payloadSize < 0 || payloadSize > 64 * 1024 * 1024) throw new IOException("invalid property payload size " + payloadSize);
            int payloadOffset = reader.position();
            String stringValue = null;
            if (looksStringLike(propertyName, propertyType, payloadSize)) {
                int index = reader.u16At(payloadOffset);
                stringValue = reader.stringAt(index);
            }
            byte[] payload = payloadSize <= 4096 ? reader.bytes(payloadOffset, payloadSize) : null;
            reader.skip(payloadSize);
            properties.add(new Property(propertyName, propertyType, payloadOffset, payloadSize, stringValue, payload));
        }

        if (objectEnd < reader.position() || objectEnd >= reader.size()) throw new IOException("invalid property object end for " + className);
        int classVersion = reader.u16();
        int classPayloadOffset = reader.position();
        int classPayloadSize = Math.max(0, objectEnd - classPayloadOffset);
        byte[] classPayload = null;
        if ("eCVegetation_PS".equals(className) && classPayloadSize > 0) {
            classPayload = reader.bytes(classPayloadOffset, classPayloadSize);
        }
        reader.seek(objectEnd);
        int deadcode = reader.s32();
        if (deadcode != 0xdeadc0de) throw new IOException("bad property-set deadcode for " + className + ": 0x" + Integer.toHexString(deadcode));
        return new PropertySet(className, classVersion, properties, classPayload);
    }

    private static boolean looksStringLike(String propertyName, String propertyType, int payloadSize) {
        if (payloadSize != 2) return false;
        if (propertyType.contains("String")) return true;
        return propertyName.equals("ResourceFileName") || propertyName.equals("ResourceFilePath") || propertyName.equals("MeshFileName");
    }

    public int version() { return version; }
    public List<String> stringtable() { return stringtable; }
    public List<Entity> entities() { return entities; }
    public int endOffset() { return endOffset; }

    public int meshEntityCount() {
        int count = 0;
        for (Entity entity : entities) if (entity.meshResource() != null) count++;
        return count;
    }

    public int speedTreeEntityCount() {
        int count = 0;
        for (Entity entity : entities) if (entity.speedTreeResource() != null) count++;
        return count;
    }

    public int renderResourceEntityCount() {
        int count = 0;
        for (Entity entity : entities) if (entity.renderResource() != null) count++;
        return count;
    }

    private static final class Reader {
        private final ByteBuffer buffer;
        private List<String> stringtable = Collections.emptyList();

        private Reader(byte[] bytes) {
            buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        private void setStringtable(List<String> strings) { stringtable = strings; }
        private List<String> stringtable() { return stringtable; }
        private int position() { return buffer.position(); }
        private int size() { return buffer.capacity(); }
        private int remaining() { return buffer.remaining(); }
        private void seek(int position) throws IOException {
            if (position < 0 || position > buffer.capacity()) throw new IOException("seek outside node: " + position);
            buffer.position(position);
        }

        private void expectAscii(String expected, String what) throws IOException {
            byte[] bytes = expected.getBytes(StandardCharsets.US_ASCII);
            for (byte expectedByte : bytes) {
                if (!buffer.hasRemaining() || buffer.get() != expectedByte) throw new IOException("invalid " + what);
            }
        }

        private void expect(byte[] expected, String what) throws IOException {
            for (byte expectedByte : expected) {
                if (!buffer.hasRemaining() || buffer.get() != expectedByte) throw new IOException("invalid " + what);
            }
        }

        private void skip(int bytes) throws IOException {
            if (bytes < 0 || buffer.remaining() < bytes) throw new IOException("truncated node while skipping " + bytes + " bytes at " + buffer.position());
            buffer.position(buffer.position() + bytes);
        }

        private void readBytes(byte[] out) throws IOException {
            if (buffer.remaining() < out.length) throw new IOException("truncated node bytes");
            buffer.get(out);
        }

        private boolean bool() throws IOException {
            if (!buffer.hasRemaining()) throw new IOException("truncated node bool");
            return buffer.get() != 0;
        }

        private int u16() throws IOException {
            if (buffer.remaining() < 2) throw new IOException("truncated node uint16");
            return buffer.getShort() & 0xffff;
        }

        private byte[] bytes(int absoluteOffset, int length) throws IOException {
            if (absoluteOffset < 0 || length < 0 || absoluteOffset + length > buffer.capacity()) throw new IOException("bytes outside node");
            byte[] out = new byte[length];
            ByteBuffer duplicate = buffer.duplicate();
            duplicate.position(absoluteOffset);
            duplicate.get(out);
            return out;
        }

        private int u16At(int absoluteOffset) throws IOException {
            if (absoluteOffset < 0 || absoluteOffset + 2 > buffer.capacity()) throw new IOException("uint16 outside node");
            return buffer.getShort(absoluteOffset) & 0xffff;
        }

        private int s32() throws IOException {
            if (buffer.remaining() < 4) throw new IOException("truncated node int32");
            return buffer.getInt();
        }

        private float f32() throws IOException {
            if (buffer.remaining() < 4) throw new IOException("truncated node float");
            return buffer.getFloat();
        }

        private float[] floats(int count) throws IOException {
            float[] out = new float[count];
            for (int i = 0; i < count; i++) out[i] = f32();
            return out;
        }

        private String hex(int length) throws IOException {
            if (buffer.remaining() < length) throw new IOException("truncated node hex bytes");
            StringBuilder out = new StringBuilder(length * 2);
            for (int i = 0; i < length; i++) out.append(String.format("%02x", buffer.get()));
            return out.toString();
        }

        private String entry() throws IOException {
            return stringAt(u16());
        }

        private String stringAt(int index) throws IOException {
            if (index < 0 || index >= stringtable.size()) throw new IOException("node stringtable index outside table: " + index);
            return stringtable.get(index);
        }
    }
}
