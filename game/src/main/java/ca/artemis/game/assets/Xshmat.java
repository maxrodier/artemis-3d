package ca.artemis.game.assets;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Semantic reader for Gothic 3 eCResourceShaderMaterial_PS .xshmat files.
 *
 * The shader graph is decoded rather than flattened: color-source roles point
 * to graph elements by their original 128-bit tokens. For rendering we expose
 * the resolved texture path for direct samplers and, recursively, the first
 * texture input of combiner graphs. Constant colors and enum payloads remain
 * available for later exact shader-graph evaluation.
 */
public final class Xshmat {

    private static final String[] DEFAULT_ROLES = {
        "diffuse", "opacity", "selfIllumination", "specular", "specularPower", "normal", "distortion"
    };

    public static final class Property {
        private final String name;
        private final String type;
        private final byte[] payload;

        private Property(String name, String type, byte[] payload) {
            this.name = name;
            this.type = type;
            this.payload = payload;
        }

        public String name() { return name; }
        public String type() { return type; }
        public byte[] payload() { return payload.clone(); }

        public boolean boolValue() { return payload.length > 0 && payload[0] != 0; }
        public int charValue() { return payload.length > 0 ? payload[0] & 0xff : 0; }
        public float floatValue() {
            return payload.length >= 4 ? ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getFloat() : 0f;
        }
        /** bTPropertyContainer enum payload: u16 serialization version + s32 enum value. */
        public int enumValue() {
            return payload.length >= 6 ? ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt(2) : 0;
        }
        public float[] floats() {
            float[] out = new float[payload.length / 4];
            ByteBuffer buffer = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < out.length; i++) out[i] = buffer.getFloat();
            return out;
        }
    }

    private static final class SerializedObject {
        final String className;
        final int objectVersion;
        final int classVersion;
        final int dataStart;
        final int end;
        final List<Property> properties;

        SerializedObject(String className, int objectVersion, int classVersion, int dataStart, int end, List<Property> properties) {
            this.className = className;
            this.objectVersion = objectVersion;
            this.classVersion = classVersion;
            this.dataStart = dataStart;
            this.end = end;
            this.properties = properties;
        }

        Property property(String name) {
            for (Property property : properties) if (property.name.equals(name)) return property;
            return null;
        }
    }

    /** One serialized shader-graph element, including its original connector payload. */
    public static final class Element {
        final SerializedObject object;
        final String token;
        final String imageFilePath;

        Element(SerializedObject object, String token, String imageFilePath) {
            this.object = object;
            this.token = token;
            this.imageFilePath = imageFilePath;
        }

        public String className() { return object.className; }
        public String token() { return token; }
        public String imageFilePath() { return imageFilePath; }
        public int classVersion() { return object.classVersion; }
        public int dataStart() { return object.dataStart; }
        public int dataEnd() { return object.end; }

        public Property property(String name) { return object.property(name); }

        /** eCColorSrcProxy/eCTexCoordSrcProxy input: component or texcoord index, or -1 when absent. */
        public int proxyComponent(byte[] bytes, int input) {
            int at = object.dataStart + input * 24;
            return at + 4 <= object.end ? ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(at) : -1;
        }

        /** eCColorSrcProxy input token (first 16 persistent GUID bytes), or null when absent. */
        public String proxyToken(byte[] bytes, int input) {
            int at = object.dataStart + input * 24 + 4;
            return at + 16 <= object.end ? hex(bytes, at, 16) : null;
        }

        /** eCColorSrcSamplerType sampler payload following its texcoord proxy. */
        public int samplerType(byte[] bytes) {
            int at = object.dataStart + 24;
            return at + 4 <= object.end ? ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(at) : 0;
        }
    }

    /** Flattened form of the common original diffuse color graph: two color/detail branches mixed by vertex alpha. */
    public static final class DiffuseGraph {
        public final DiffuseBranch first;
        public final DiffuseBranch second;
        public final boolean vertexAlphaBlend;
        public final boolean supported;

        private DiffuseGraph(DiffuseBranch first, DiffuseBranch second, boolean vertexAlphaBlend, boolean supported) {
            this.first = first;
            this.second = second;
            this.vertexAlphaBlend = vertexAlphaBlend;
            this.supported = supported;
        }

        public int shaderMode() {
            return (vertexAlphaBlend ? 1 : 0) | (first.detailTexture != null ? 2 : 0) | (second.detailTexture != null ? 4 : 0);
        }
    }

    public static final class DiffuseBranch {
        public final String colorTexture;
        public final float colorScale;
        public final String detailTexture;
        public final float detailScale;

        private DiffuseBranch(String colorTexture, float colorScale, String detailTexture, float detailScale) {
            this.colorTexture = colorTexture;
            this.colorScale = colorScale;
            this.detailTexture = detailTexture;
            this.detailScale = detailScale;
        }
    }

    private final String shaderClass;
    private final int transformationType;
    private final int blendMode;
    private final int maskReference;
    private final boolean enableSpecular;
    private final boolean disableLighting;
    private final boolean useDepthBias;
    private final Map<String, String> textureByRole;
    private final Map<String, float[]> constantByRole;
    private final Map<String, Element> elementsByToken;
    private final Map<String, String> diffuseTokenByRole;
    private final byte[] sourceBytes;
    private final int endOffset;

    private Xshmat(String shaderClass, int transformationType, int blendMode, int maskReference,
            boolean enableSpecular, boolean disableLighting, boolean useDepthBias,
            Map<String, String> textureByRole, Map<String, float[]> constantByRole,
            Map<String, Element> elementsByToken, Map<String, String> diffuseTokenByRole, byte[] sourceBytes, int endOffset) {
        this.shaderClass = shaderClass;
        this.transformationType = transformationType;
        this.blendMode = blendMode;
        this.maskReference = maskReference;
        this.enableSpecular = enableSpecular;
        this.disableLighting = disableLighting;
        this.useDepthBias = useDepthBias;
        this.textureByRole = Collections.unmodifiableMap(textureByRole);
        this.constantByRole = Collections.unmodifiableMap(constantByRole);
        this.elementsByToken = Collections.unmodifiableMap(elementsByToken);
        this.diffuseTokenByRole = Collections.unmodifiableMap(diffuseTokenByRole);
        this.sourceBytes = sourceBytes.clone();
        this.endOffset = endOffset;
    }

    public static Xshmat parse(byte[] bytes) throws IOException {
        Reader reader = new Reader(bytes);
        boolean genomeContainer = bytes.length >= 8 && bytes[0] == 'G' && bytes[1] == 'E' && bytes[2] == 'N' && bytes[3] == 'O';
        List<String> stringtable = Collections.emptyList();
        if (genomeContainer) {
            reader.expectAscii("GENOMFLE", "xshmat magic");
            reader.skip(2);
            int deadbeefOffset = reader.s32();
            if (deadbeefOffset <= 0 || deadbeefOffset + 5 >= bytes.length) throw new IOException("invalid xshmat stringtable offset");
            stringtable = readStringtable(bytes, deadbeefOffset + 4);
            reader.setStringtable(stringtable);
        }

        SerializedObject materialObject = readObject(reader);
        if (!"eCResourceShaderMaterial_PS".equals(materialObject.className)) {
            throw new IOException("expected eCResourceShaderMaterial_PS, got " + materialObject.className);
        }
        reader.seek(materialObject.dataStart);
        int resourceVersion = reader.u16();
        if (resourceVersion != 0x1e) throw new IOException("unsupported shader material resource version " + resourceVersion);
        reader.skip(4); // resource byte size

        SerializedObject shader = readObject(reader);
        if (!shader.className.startsWith("eCShader")) throw new IOException("unexpected embedded shader class " + shader.className);

        int transformationType = enumProperty(shader, "TransformationType");
        int blendMode = enumProperty(shader, "BlendMode");
        int maskReference = charProperty(shader, "MaskReference");
        boolean enableSpecular = boolProperty(shader, "EnableSpecular");
        boolean disableLighting = boolProperty(shader, "DisableLighting");
        boolean useDepthBias = boolProperty(shader, "UseDepthBias");

        Map<String, Element> elementsByToken = new HashMap<>();
        List<Element> elements = readShaderElements(reader, shader, stringtable);
        for (Element element : elements) elementsByToken.put(element.token, element);

        Map<String, String> textureByRole = new HashMap<>();
        Map<String, float[]> constantByRole = new HashMap<>();
        Map<String, String> diffuseTokenByRole = new HashMap<>();
        String[] roles = shaderRoles(shader.className, shader.classVersion);
        if (roles != null) {
            for (int role = 0; role < roles.length; role++) {
                int base = shader.dataStart + role * 24;
                String token = hex(bytes, base + 4, 16);
                String roleName = roles[role];
                diffuseTokenByRole.put(roleName, token);
                String image = resolveImage(bytes, token, elementsByToken, 0);
                if (image != null) textureByRole.put(roleName, image);
                Element element = elementsByToken.get(token);
                if (element != null && "eCColorSrcConstant".equals(element.object.className)) {
                    Property color = element.object.property("Color");
                    Property alpha = element.object.property("Alpha");
                    if (color != null && color.payload.length >= 16) constantByRole.put(roleName, color.floats());
                    else if (alpha != null && alpha.payload.length >= 4) constantByRole.put(roleName, alpha.floats());
                }
            }
        }

        return new Xshmat(shader.className, transformationType, blendMode, maskReference, enableSpecular,
            disableLighting, useDepthBias, textureByRole, constantByRole, elementsByToken, diffuseTokenByRole,
            bytes, materialObject.end);
    }

    private static List<Element> readShaderElements(Reader reader, SerializedObject shader, List<String> stringtable) throws IOException {
        String className = shader.className;
        String[] roles = shaderRoles(className, shader.classVersion);
        int proxyCount = roles == null ? 0 : roles.length;
        // After class-specific proxies: u16 shader-base version, u16 element-base
        // version, 20-byte token, 16-byte editor rect, then the element list.
        int listCountOffset = shader.dataStart + proxyCount * 24 + 2 + 2 + 20 + 16;
        if (proxyCount == 0 || listCountOffset + 4 > shader.end) return Collections.emptyList();
        reader.seek(listCountOffset);
        int count = reader.s32();
        if (count < 0 || count > 512) throw new IOException("invalid shader element count " + count);
        List<Element> elements = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            SerializedObject object = readObject(reader);
            // eCShaderElementBase is the terminal inherited payload: 20-byte token
            // plus 16-byte rect. The final valid dword is compiler-authored noise;
            // the persistent identity is the first 16 GUID bytes.
            int tokenStart = object.end - 36;
            if (tokenStart < object.dataStart) throw new IOException("truncated shader element " + object.className);
            String token = hex(reader.bytes(), tokenStart, 16);
            Property image = object.property("ImageFilePath");
            String imagePath = null;
            if (image != null && image.payload.length >= 2) {
                int value = (image.payload[0] & 0xff) | ((image.payload[1] & 0xff) << 8);
                if (!stringtable.isEmpty()) {
                    if (value < stringtable.size()) imagePath = stringtable.get(value);
                } else if (value <= image.payload.length - 2) {
                    imagePath = new String(image.payload, 2, value, StandardCharsets.ISO_8859_1);
                }
            }
            elements.add(new Element(object, token, imagePath));
            reader.seek(object.end); // nested subclasses have no deadcode
        }
        return elements;
    }

    private static String[] shaderRoles(String className, int classVersion) {
        switch (className) {
            case "eCShaderDefault":
                return classVersion > 1
                    ? DEFAULT_ROLES
                    : new String[] {"diffuse", "opacity", "selfIllumination", "specular", "specularPower", "normal"};
            case "eCShaderLeaf":
                return new String[] {"diffuse", "specular", "specularPower", "normal"};
            case "eCShaderParticle":
                return classVersion > 1 ? new String[] {"diffuse", "distortion"} : new String[] {"diffuse"};
            case "eCShaderSkin":
                return new String[] {"diffuse", "opacity", "selfIllumination", "specular", "specularPower", "normal", "subSurface"};
            case "eCShaderWater":
                return classVersion > 1
                    ? new String[] {"diffuse", "staticBump", "flowingBump", "specular", "specularPower", "reflection", "distortion"}
                    : new String[] {"diffuse", "staticBump", "flowingBump", "specular", "specularPower", "reflection"};
            default:
                return null;
        }
    }

    private static String resolveImage(byte[] bytes, String token, Map<String, Element> elements, int depth) {
        if (depth > 8) return null;
        Element element = elements.get(token);
        if (element == null) return null;
        if (element.imageFilePath != null && !element.imageFilePath.isEmpty()) return element.imageFilePath;
        int proxyCount;
        if ("eCColorSrcCombiner".equals(element.object.className)) proxyCount = 2;
        else if ("eCColorSrcBlend".equals(element.object.className)) proxyCount = 3;
        else return null;
        // Combiner/blend subclass data starts with eCColorSrcProxy structs
        // (s32 component + 20-byte bCGuid). Prefer the first image-bearing input;
        // constants and blend-control inputs do not need to be flattened merely
        // to find the diffuse texture resource.
        for (int input = 0; input < proxyCount; input++) {
            int guid = element.object.dataStart + input * 24 + 4;
            if (guid + 16 > element.object.end) break;
            String image = resolveImage(bytes, hex(bytes, guid, 16), elements, depth + 1);
            if (image != null) return image;
        }
        return null;
    }


    private static SerializedObject readObject(Reader reader) throws IOException {
        reader.expect(new byte[] {1, 0, 1, 1, 0, 1}, "serialized subclass identifier");
        String className = reader.entry();
        reader.skip(5);
        int objectVersion = reader.u16();
        int size = reader.s32();
        if (size < 0) throw new IOException("negative serialized object size for " + className);
        int objectEnd = reader.position() + size;
        if (objectEnd > reader.size()) throw new IOException("serialized object outside file: " + className);
        if (objectVersion == 1) reader.entry();
        if (objectVersion <= 0x51) reader.skip(20);
        reader.skip(2); // property class version
        int propertyCount = reader.s32();
        if (propertyCount < 0 || propertyCount > 1024) throw new IOException("invalid material property count " + propertyCount);
        List<Property> properties = new ArrayList<>(propertyCount);
        for (int i = 0; i < propertyCount; i++) {
            String propertyName = reader.entry();
            String propertyType = reader.entry();
            reader.skip(2);
            int payloadSize = reader.s32();
            if (payloadSize < 0 || payloadSize > 16 * 1024 * 1024) throw new IOException("invalid material property size " + payloadSize);
            byte[] payload = new byte[payloadSize];
            reader.readBytes(payload);
            properties.add(new Property(propertyName, propertyType, payload));
        }
        int classVersion = reader.u16();
        return new SerializedObject(className, objectVersion, classVersion, reader.position(), objectEnd, properties);
    }

    private static List<String> readStringtable(byte[] bytes, int offset) throws IOException {
        Reader table = new Reader(bytes);
        table.seek(offset);
        boolean active = table.bool();
        List<String> strings = new ArrayList<>();
        if (!active) return strings;
        int count = table.s32();
        if (count < 0 || count > 1_000_000) throw new IOException("invalid xshmat stringtable count " + count);
        for (int i = 0; i < count; i++) {
            int length = table.u16();
            byte[] stringBytes = new byte[length];
            table.readBytes(stringBytes);
            strings.add(new String(stringBytes, StandardCharsets.ISO_8859_1));
        }
        return strings;
    }

    private static int enumProperty(SerializedObject object, String name) {
        Property property = object.property(name);
        return property == null ? 0 : property.enumValue();
    }

    private static int charProperty(SerializedObject object, String name) {
        Property property = object.property(name);
        return property == null ? 0 : property.charValue();
    }

    private static boolean boolProperty(SerializedObject object, String name) {
        Property property = object.property(name);
        return property != null && property.boolValue();
    }

    private static String hex(byte[] bytes, int offset, int length) {
        StringBuilder out = new StringBuilder(length * 2);
        for (int i = 0; i < length; i++) out.append(String.format("%02x", bytes[offset + i]));
        return out.toString();
    }

    /**
     * Flattens the diffuse role for the dominant Gothic terrain/prop graph shapes:
     * a sampler, sampler×detail sampler, or a vertex-alpha blend of two such branches.
     * Unsupported operations are reported rather than guessed; callers may fall back
     * to the first image in the original graph.
     */
    public DiffuseGraph diffuseGraph() {
        String rootToken = diffuseTokenByRole.get("diffuse");
        Element root = elementsByToken.get(rootToken);
        if (root == null) return new DiffuseGraph(null, null, false, false);
        if ("eCColorSrcBlend".equals(root.className()) && isVertexAlphaProxy(root, 2)) {
            DiffuseBranch first = flattenDiffuseBranch(elementInput(root, 0), 0);
            DiffuseBranch second = flattenDiffuseBranch(elementInput(root, 1), 0);
            return new DiffuseGraph(first, second, true, first != null && second != null);
        }
        DiffuseBranch single = flattenDiffuseBranch(root, 0);
        return new DiffuseGraph(single, single, false, single != null);
    }

    private boolean isVertexAlphaProxy(Element element, int input) {
        Element target = elementInput(element, input);
        return target != null && "eCColorSrcVertexColor".equals(target.className())
            && element.proxyComponent(sourceBytes, input) == 5;
    }

    private Element elementInput(Element element, int input) {
        String token = element.proxyToken(sourceBytes, input);
        return token == null ? null : elementsByToken.get(token);
    }

    private DiffuseBranch flattenDiffuseBranch(Element element, int depth) {
        if (element == null || depth > 4) return null;
        if ("eCColorSrcSampler".equals(element.className())) {
            return new DiffuseBranch(element.imageFilePath, texcoordScale(elementInput(element, 0), 0), null, 0f);
        }
        if (!"eCColorSrcCombiner".equals(element.className())) return null;
        Property combinerType = element.property("CombinerType");
        if (combinerType == null || combinerType.enumValue() != 2) return null; // multiply only
        DiffuseBranch first = flattenDiffuseBranch(elementInput(element, 0), depth + 1);
        DiffuseBranch second = flattenDiffuseBranch(elementInput(element, 1), depth + 1);
        if (first == null || second == null || first.detailTexture != null || second.detailTexture != null) return null;
        return new DiffuseBranch(first.colorTexture, first.colorScale, second.colorTexture, second.colorScale);
    }

    private float texcoordScale(Element element, int depth) {
        if (element == null || depth > 4) return 1f;
        float inherited = texcoordScale(elementInput(element, 0), depth + 1);
        float local = 1f;
        if ("eCTexCoordSrcScale".equals(element.className())) {
            Property scale = element.property("Scale");
            if (scale != null && scale.payload.length >= 4) local = scale.floats()[0];
        }
        return inherited * local;
    }

    public String shaderClass() { return shaderClass; }
    public int transformationType() { return transformationType; }
    /** eEShaderMaterialBlendMode: 0 normal, 1 masked, 2 alpha, 3 modulate, 4 alpha-modulate, 5 translucent, 6 darken, 7 brighten, 8 invisible. */
    public int blendMode() { return blendMode; }
    public int maskReference() { return maskReference; }
    public boolean enableSpecular() { return enableSpecular; }
    public boolean disableLighting() { return disableLighting; }
    public boolean useDepthBias() { return useDepthBias; }
    public Map<String, String> textureByRole() { return textureByRole; }
    public Map<String, float[]> constantByRole() { return constantByRole; }
    /** Shader elements keyed by their persistent 16-byte token hex. */
    public Map<String, Element> elementsByToken() { return elementsByToken; }
    /** Root token hex for each shader color-source role. */
    public Map<String, String> tokenByRole() { return diffuseTokenByRole; }
    /** Original serialized file bytes for connector payloads. */
    public byte[] sourceBytes() { return sourceBytes.clone(); }
    public int endOffset() { return endOffset; }

    public String diffuseTexture() { return textureByRole.get("diffuse"); }
    public String normalTexture() { return textureByRole.get("normal"); }

    /** Canonical compiled-image lookup name: extensions are stripped by Adanos/VFS resolution. */
    public static String compiledImageName(String materialImagePath) {
        if (materialImagePath == null) return null;
        String normalized = materialImagePath.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        if (slash >= 0) normalized = normalized.substring(slash + 1);
        int dot = normalized.lastIndexOf('.');
        if (dot > 0) normalized = normalized.substring(0, dot);
        return normalized.toLowerCase(Locale.ROOT);
    }

    private static final class Reader {
        private final ByteBuffer buffer;
        private final byte[] bytes;
        private List<String> stringtable = Collections.emptyList();

        private Reader(byte[] bytes) {
            this.bytes = bytes;
            buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        }

        byte[] bytes() { return bytes; }
        private void setStringtable(List<String> strings) { stringtable = strings; }
        private int position() { return buffer.position(); }
        private int size() { return buffer.capacity(); }
        private void seek(int position) throws IOException {
            if (position < 0 || position > buffer.capacity()) throw new IOException("seek outside xshmat: " + position);
            buffer.position(position);
        }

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
            if (count < 0 || buffer.remaining() < count) throw new IOException("truncated xshmat while skipping " + count + " bytes");
            buffer.position(buffer.position() + count);
        }

        private void readBytes(byte[] out) throws IOException {
            if (buffer.remaining() < out.length) throw new IOException("truncated xshmat bytes");
            buffer.get(out);
        }

        private boolean bool() throws IOException {
            if (!buffer.hasRemaining()) throw new IOException("truncated xshmat bool");
            return buffer.get() != 0;
        }

        private int u16() throws IOException {
            if (buffer.remaining() < 2) throw new IOException("truncated xshmat uint16");
            return buffer.getShort() & 0xffff;
        }

        private int s32() throws IOException {
            if (buffer.remaining() < 4) throw new IOException("truncated xshmat int32");
            return buffer.getInt();
        }

        private String entry() throws IOException {
            int value = u16();
            if (!stringtable.isEmpty()) {
                if (value >= stringtable.size()) throw new IOException("xshmat stringtable index outside table: " + value);
                return stringtable.get(value);
            }
            if (value > 4096 || buffer.remaining() < value) throw new IOException("invalid xshmat string length " + value);
            byte[] stringBytes = new byte[value];
            buffer.get(stringBytes);
            return new String(stringBytes, StandardCharsets.ISO_8859_1);
        }
    }
}
