package ca.artemis.game.world.speedtree;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.meshoptimizer.MeshOptimizer;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Arrays;

/**
 * Lower tree mesh LODs derived from LOD0, so that distance only changes detail: bark and
 * fronds are simplified, leaf cards are thinned and the survivors enlarged. Nothing is
 * allowed to grow past the LOD0 bounds.
 */
final class SptDerivedLods {
    /** Per level: bark and frond index ratio, their max relative error, leaf keep stride, leaf card scale. */
    private static final float[][] LEVELS = {
        {0.5f, 0.01f, 2, 1.3f},
        {0.2f, 0.03f, 4, 1.65f},
    };
    private static final int EXTREME_DIRECTIONS = 16;

    static SptRuntimeTree.Built[] build(SptRuntimeTree.Built full) {
        SptRuntimeTree.Built[] out = new SptRuntimeTree.Built[LEVELS.length + 1];
        out[0] = full;
        for (int l = 0; l < LEVELS.length; l++) {
            float[] level = LEVELS[l];
            out[l + 1] = full.withParts(simplify(full.bark, level[0], level[1]),
                    thinLeaves(full.leaves, (int) level[2], level[3]),
                    simplify(full.fronds, level[0], level[1]));
        }
        return out;
    }

    private static SptRuntimeTree.Part simplify(SptRuntimeTree.Part part, float ratio, float error) {
        if (part.indices.length < 36) return part;
        FloatBuffer positions = MemoryUtil.memAllocFloat(part.positions.length);
        IntBuffer source = MemoryUtil.memAllocInt(part.indices.length);
        IntBuffer target = MemoryUtil.memAllocInt(part.indices.length);
        try {
            positions.put(part.positions).flip();
            source.put(part.indices).flip();
            long wanted = (long) (part.indices.length * ratio) / 3 * 3;
            int count = (int) MeshOptimizer.meshopt_simplify(target, source, positions,
                    part.positions.length / 3, 12, wanted, error, 0, null);
            int[] indices = new int[count];
            target.get(0, indices);
            return compact(part, indices, part.positions);
        } finally {
            MemoryUtil.memFree(positions);
            MemoryUtil.memFree(source);
            MemoryUtil.memFree(target);
        }
    }

    /** Leaf meshes are 4 vertices and 6 indices per card, billboarded around the card centre. */
    private static SptRuntimeTree.Part thinLeaves(SptRuntimeTree.Part part, int stride, float scale) {
        int cards = part.positions.length / 12;
        if (cards == 0) return part;
        float[] center = part.centers;
        float[] reach = new float[cards];
        float radial = 0f, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        float[] min = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
        float[] max = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int c = 0; c < cards; c++) {
            for (int v = c * 4; v < c * 4 + 4; v++) {
                float x = part.positions[v * 3] - center[v * 3];
                float y = part.positions[v * 3 + 1] - center[v * 3 + 1];
                float z = part.positions[v * 3 + 2] - center[v * 3 + 2];
                reach[c] = Math.max(reach[c], (float) Math.sqrt(x * x + y * y + z * z));
            }
            int i = c * 12;
            radial = Math.max(radial, (float) Math.hypot(center[i], center[i + 2]) + reach[c]);
            minY = Math.min(minY, center[i + 1] - reach[c]);
            maxY = Math.max(maxY, center[i + 1] + reach[c]);
            for (int k = 0; k < 3; k++) {
                min[k] = Math.min(min[k], center[i + k]);
                max[k] = Math.max(max[k], center[i + k]);
            }
        }

        // one card out of every `stride` spatial neighbours (Morton order keeps coverage even)
        long[] order = new long[cards];
        for (int c = 0; c < cards; c++) {
            long code = 0;
            for (int k = 0; k < 3; k++) {
                int q = (int) ((center[c * 12 + k] - min[k]) / Math.max(1e-3f, max[k] - min[k]) * 255f);
                for (int bit = 0; bit < 8; bit++) code |= (long) ((q >> bit) & 1) << (bit * 3 + k);
            }
            order[c] = code << 32 | c;
        }
        Arrays.sort(order);
        boolean[] keep = new boolean[cards];
        for (int i = 0; i < cards; i += stride) keep[(int) order[i]] = true;

        // silhouette cards: highest, lowest and furthest out in each horizontal direction
        for (int d = 0; d < EXTREME_DIRECTIONS + 2; d++) {
            double angle = d * 2 * Math.PI / EXTREME_DIRECTIONS;
            float best = -Float.MAX_VALUE;
            int bestCard = 0;
            for (int c = 0; c < cards; c++) {
                int i = c * 12;
                float support = reach[c] + (d == EXTREME_DIRECTIONS ? center[i + 1]
                        : d == EXTREME_DIRECTIONS + 1 ? -center[i + 1]
                        : (float) (center[i] * Math.cos(angle) + center[i + 2] * Math.sin(angle)));
                if (support > best) { best = support; bestCard = c; }
            }
            keep[bestCard] = true;
        }

        float[] positions = part.positions.clone();
        int[] indices = new int[part.indices.length];
        int count = 0;
        for (int c = 0; c < cards; c++) {
            if (!keep[c]) continue;
            int i = c * 12;
            float room = Math.min(radial - (float) Math.hypot(center[i], center[i + 2]),
                    Math.min(maxY - center[i + 1], center[i + 1] - minY));
            float grow = Math.max(1f, Math.min(scale, room / Math.max(1e-3f, reach[c])));
            for (int v = c * 4; v < c * 4 + 4; v++) {
                for (int k = v * 3; k < v * 3 + 3; k++) positions[k] = center[k] + (part.positions[k] - center[k]) * grow;
            }
            System.arraycopy(part.indices, c * 6, indices, count, 6);
            count += 6;
        }
        return compact(part, Arrays.copyOf(indices, count), positions);
    }

    /** New part holding only the referenced vertices. */
    private static SptRuntimeTree.Part compact(SptRuntimeTree.Part part, int[] indices, float[] positions) {
        int[] remap = new int[positions.length / 3];
        Arrays.fill(remap, -1);
        int[] source = new int[remap.length];
        int used = 0;
        for (int i = 0; i < indices.length; i++) {
            int v = indices[i];
            if (remap[v] < 0) {
                remap[v] = used;
                source[used++] = v;
            }
            indices[i] = remap[v];
        }
        return new SptRuntimeTree.Part(pick(positions, source, used, 3), pick(part.normals, source, used, 3),
                pick(part.uvs, source, used, 2), pick(part.centers, source, used, 3),
                pick(part.shades, source, used, 1), indices);
    }

    private static float[] pick(float[] values, int[] source, int count, int width) {
        float[] out = new float[count * width];
        for (int i = 0; i < count; i++) System.arraycopy(values, source[i] * width, out, i * width, width);
        return out;
    }
}
