package ca.artemis.game.physics;

import java.io.RandomAccessFile;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Writes collision_report.tsv (stem, instances, category) for every meshset so classification
 * can be reviewed. Usage: java -cp ... ca.artemis.game.physics.CollisionReport [cookedDir]
 */
public final class CollisionReport {

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args.length > 0 ? args[0] : java.nio.file.Path.of(System.getProperty("user.home"), "Data", "Gothic3_Remake", "assets", "cooked").toString());
        CollisionFilter filter = new CollisionFilter(dir.resolve("collision_overrides.tsv"));
        // mesh bounding radii for world-size estimates (cm; instance scale converts to m)
        FileChannel mc = new RandomAccessFile(dir.resolve("meshes.cmesh").toFile(), "r").getChannel();
        java.nio.MappedByteBuffer mbuf = mc.map(FileChannel.MapMode.READ_ONLY, 0, mc.size());
        mbuf.order(ByteOrder.LITTLE_ENDIAN);
        int meshCount = mbuf.getInt(4);
        float[] radii = new float[meshCount];
        long pos = 8;
        for (int i = 0; i < meshCount; i++) {
            int slen = mbuf.getInt((int) pos); pos += 4 + slen;
            int vc = mbuf.getInt((int) pos), ic = mbuf.getInt((int) pos + 4);
            radii[i] = mbuf.getFloat((int) pos + 20);
            pos += 24;
            int ranges = mbuf.getInt((int) pos); pos += 4;
            for (int r = 0; r < ranges; r++) {
                int mlen = mbuf.getInt((int) pos);
                pos += 4 + mlen + 8;
            }
            pos += (long) vc * 48 + (long) ic * 4 + (long) vc * 16;
        }
        FileChannel ch = new RandomAccessFile(dir.resolve("instances.cinst").toFile(), "r").getChannel();
        MappedByteBuffer b = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
        b.order(ByteOrder.LITTLE_ENDIAN);
        int n = b.getInt(4);
        long ip = 8;
        List<String> rows = new ArrayList<>();
        long[] perCat = new long[3];
        for (int i = 0; i < n; i++) {
            int sl = b.getInt((int) ip); ip += 4;
            byte[] nb = new byte[sl];
            for (int k = 0; k < sl; k++) nb[k] = b.get((int) ip + k);
            ip += sl;
            int lod0 = b.getInt((int) ip);
            ip += 16;
            int ni = b.getInt((int) ip); ip += 4;
            int nc = b.getInt((int) ip); ip += 4;
            long cellsEnd = ip + (long) nc * 32;
            // worst-case diameter over instances: bradius x2 x max instance scale
            float diameter = lod0 >= 0 ? radii[lod0] * 2f : 0f;
            float maxScale = 0f;
            for (int k = 0; k < ni; k++) {
                long base = cellsEnd + (long) k * 64;
                float m0 = b.getFloat((int) base), m1 = b.getFloat((int) base + 4), m2 = b.getFloat((int) base + 8);
                maxScale = Math.max(maxScale, (float) Math.sqrt(m0 * m0 + m1 * m1 + m2 * m2));
            }
            diameter *= maxScale;
            ip = cellsEnd + (long) ni * 64;
            String stem = new String(nb);
            CollisionFilter.Category c = filter.classify(stem, diameter);
            perCat[c.ordinal()] += ni;
            rows.add(c + "\t" + ni + "\t" + stem);
        }
        rows.sort((x, y) -> {
            int cx = x.split("\t")[0].compareTo(y.split("\t")[0]);
            return cx != 0 ? cx : Integer.parseInt(y.split("\t")[1]) - Integer.parseInt(x.split("\t")[1]);
        });
        Files.write(dir.resolve("collision_report.tsv"), rows);
        System.out.printf("landscape=%d solid=%d ignored=%d instances; report: %s%n",
            perCat[0], perCat[1], perCat[2], dir.resolve("collision_report.tsv"));
    }
}
