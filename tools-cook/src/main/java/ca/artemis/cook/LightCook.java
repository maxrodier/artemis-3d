package ca.artemis.cook;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Cooks the authored Gothic 3 static point lights (assets_extracted/lights.tsv, from tools/LightDump.java)
 * into assets/cooked/lights.clit.
 *
 * G3 world position (x, y-up, z) -> render space (x, z, y) / 100 (verified against entity instance matrices);
 * the light's local offset (usually 0,150,0 = 1.5 m up) is added on the up axis.
 *
 * Format (little endian): int magic 'LIT1', int count, then per light 8 floats:
 *   x, y, z, radius(m), r, g, b, intensity
 * G3 stores no intensity (its lights were baked), so intensity is derived from the range so that
 * illuminance at half range is ~1.0 (windowed inverse-square falloff, see light.frag).
 */
public final class LightCook {

    private static final int MAGIC = 0x3154494C; // 'LIT1' little endian

    public static void main(String[] args) throws IOException {
        String root = args.length > 0 ? args[0] : System.getProperty("artemis.gothic3.root", System.getenv().getOrDefault("ARTEMIS_GOTHIC3_ROOT", java.nio.file.Path.of(System.getProperty("user.home"), "Data", "Gothic3_Remake").toString()));
        cook(Path.of(root + "/assets_extracted/lights.tsv"), Path.of(root + "/assets/cooked/lights.clit"));
    }

    public static void cook(Path tsv, Path out) throws IOException {
        if (!Files.exists(tsv)) {
            System.out.println("[cook] no lights.tsv at " + tsv);
            return;
        }
        List<float[]> lights = new ArrayList<>();
        for (String line : Files.readAllLines(tsv)) {
            String[] t = line.split("\t", -1);
            if (t.length < 15 || t[0].equals("file")) continue;
            try {
                double x = Double.parseDouble(t[3]), y = Double.parseDouble(t[4]), z = Double.parseDouble(t[5]);
                float[] col = parse3(t[6], new float[]{1f, 0.8f, 0.5f});
                float range = t[7].equals("-") ? 800f : Float.parseFloat(t[7]);
                float[] off = parse3(t[14], new float[]{0, 0, 0});
                float radius = Math.max(1f, range / 100f);
                float intensity = Math.max(3f, Math.min(60f, radius * radius / 4f));
                lights.add(new float[]{
                    (float) ((x + off[0]) / 100.0), (float) ((z + off[2]) / 100.0), (float) ((y + off[1]) / 100.0),
                    radius, clamp01(col[0]), clamp01(col[1]), clamp01(col[2]), intensity});
            } catch (NumberFormatException e) {
                // skip malformed row
            }
        }
        ByteBuffer bb = ByteBuffer.allocate(8 + lights.size() * 32).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(MAGIC).putInt(lights.size());
        for (float[] l : lights) for (float v : l) bb.putFloat(v);
        Files.createDirectories(out.getParent());
        Files.write(out, bb.array());
        System.out.println("[cook] lights.clit: " + lights.size() + " lights");
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float[] parse3(String s, float[] def) {
        if (s == null || s.equals("-")) return def;
        String[] p = s.split(",");
        if (p.length < 3) return def;
        return new float[]{Float.parseFloat(p[0]), Float.parseFloat(p[1]), Float.parseFloat(p[2])};
    }
}
