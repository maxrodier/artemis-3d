package ca.artemis.game.anim;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import ca.artemis.engine.anim.Skeleton;

/**
 * Loader for cooked `.cxact` actors written by AnimCook. All data stays in the G3
 * native frame (cm, y-up) — instance transforms convert to render space exactly like
 * static meshes.
 */
public class CookedActor {

    public static final int CXACT_MAGIC = 0x43584131; // CXA1

    public static class MaterialRange {
        public final String material;
        public final int firstIndex;
        public final int indexCount;

        MaterialRange(String material, int firstIndex, int indexCount) {
            this.material = material;
            this.firstIndex = firstIndex;
            this.indexCount = indexCount;
        }
    }

    public final Skeleton skeleton;
    public final MaterialRange[] ranges;
    public final int vertexCount;
    public final int indexCount;
    public final float[] bounds;          // center xyz + radius
    public final float[] vertices;        // 12 floats per vertex (pos3 norm3 uv2 col4)
    public final int[] indices;
    public final float[] tangents;        // 4 floats per vertex
    public final byte[] boneData;         // 16 bytes per vertex: 8 u8 bone indices + 8 u8 weights

    private CookedActor(Skeleton skeleton, MaterialRange[] ranges, int vertexCount, int indexCount,
            float[] bounds, float[] vertices, int[] indices, float[] tangents, byte[] boneData) {
        this.skeleton = skeleton;
        this.ranges = ranges;
        this.vertexCount = vertexCount;
        this.indexCount = indexCount;
        this.bounds = bounds;
        this.vertices = vertices;
        this.indices = indices;
        this.tangents = tangents;
        this.boneData = boneData;
    }

    public static CookedActor load(Path file) throws IOException {
        byte[] bytes;
        try (InputStream in = Files.newInputStream(file)) {
            bytes = in.readAllBytes();
        }
        ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (buf.getInt() != CXACT_MAGIC) {
            throw new IOException("not a cxact file: " + file);
        }
        // skeleton
        int boneCount = buf.getInt();
        String[] names = new String[boneCount];
        int[] parentIndex = new int[boneCount];
        float[] restPos = new float[boneCount * 3];
        float[] restRot = new float[boneCount * 4];
        float[] invBind = new float[boneCount * 16];
        for (int b = 0; b < boneCount; b++) {
            names[b] = readUtf(buf);
            parentIndex[b] = buf.getInt();
            for (int k = 0; k < 3; k++) restPos[b * 3 + k] = buf.getFloat();
            for (int k = 0; k < 4; k++) restRot[b * 4 + k] = buf.getFloat();
            for (int k = 0; k < 16; k++) invBind[b * 16 + k] = buf.getFloat();
        }
        Skeleton skeleton = Skeleton.fromFlatArrays(names, parentIndex, restPos, restRot, invBind);
        // mesh
        int rangeCount = buf.getInt();
        MaterialRange[] ranges = new MaterialRange[rangeCount];
        for (int r = 0; r < rangeCount; r++) {
            ranges[r] = new MaterialRange(readUtf(buf), buf.getInt(), buf.getInt());
        }
        int vertexCount = buf.getInt();
        int indexCount = buf.getInt();
        float[] bounds = new float[4];
        for (int k = 0; k < 4; k++) bounds[k] = buf.getFloat();
        float[] vertices = new float[vertexCount * 12];
        for (int i = 0; i < vertices.length; i++) vertices[i] = buf.getFloat();
        int[] indices = new int[indexCount];
        for (int i = 0; i < indexCount; i++) indices[i] = buf.getInt();
        float[] tangents = new float[vertexCount * 4];
        for (int i = 0; i < tangents.length; i++) tangents[i] = buf.getFloat();
        byte[] boneData = new byte[vertexCount * 16];
        buf.get(boneData);
        return new CookedActor(skeleton, ranges, vertexCount, indexCount, bounds, vertices, indices, tangents, boneData);
    }

    private static String readUtf(ByteBuffer buf) {
        int len = buf.getInt();
        byte[] b = new byte[len];
        buf.get(b);
        return new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }
}
