package ca.artemis.cook;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Converts Radiance .hdr equirectangular skies (assets_src/sky) into compact runtime files
 * (assets/cooked/sky/NAME.sky): header + RGB9E5 pixels (VK_FORMAT_E5B9G9R9_UFLOAT_PACK32).
 *
 * Panorama convention (must match light.frag): azimuth phi = atan2(dir.y, dir.x) maps to
 * u = phi / 2pi + 0.5, elevation theta = asin(dir.z) maps to v = 0.5 - theta / pi (row 0 = up).
 *
 * Header (little endian): int magic 'SKY1', int width, int height, float lightAzimuth (azimuth of the
 * brightest spot: the sun, or the moon for the night panorama), float lightElevation, float horizon
 * r,g,b (mean radiance within +-6 degrees of the horizon), float exposure (scale that brings the median
 * upper-hemisphere luminance to a per-sky target), then width*height ints (pixel data at byte offset 36).
 */
public final class SkyCook {

    private static final int MAGIC = 0x31594B53; // 'SKY1' little endian

    public static void main(String[] args) throws IOException {
        String root = args.length > 0 ? args[0] : System.getProperty("artemis.gothic3.root", System.getenv().getOrDefault("ARTEMIS_GOTHIC3_ROOT", java.nio.file.Path.of(System.getProperty("user.home"), "Data", "Gothic3_Remake").toString()));
        cookAll(Path.of(root + "/assets_src/sky"), Path.of(root + "/assets/cooked/sky"));
    }

    public static void cookAll(Path srcDir, Path outDir) throws IOException {
        if (!Files.isDirectory(srcDir)) {
            System.out.println("[cook] no sky sources in " + srcDir);
            return;
        }
        Files.createDirectories(outDir);
        List<Path> files;
        try (var s = Files.list(srcDir)) {
            files = s.filter(p -> p.toString().endsWith(".hdr")).sorted().collect(Collectors.toList());
        }
        for (Path f : files) {
            String name = f.getFileName().toString().replaceAll("^qwantani_|^kloofendal_|_puresky_2k\\.hdr$", "");
            Path out = outDir.resolve(name + ".sky");
            if (Files.exists(out) && Files.getLastModifiedTime(out).toMillis() >= Files.getLastModifiedTime(f).toMillis()) continue;
            cook(f, out, name);
            System.out.println("[cook] sky " + name + " -> " + out.getFileName());
        }
    }

    /** target median luminance of the upper hemisphere after exposure (scene-referred, our lit world is ~0.3-1) */
    private static float targetMedian(String name) {
        switch (name) {
            case "night": return 0.006f;
            case "overcast": return 0.5f;
            case "dusk_1": return 0.18f;
            case "sunrise": case "sunset": return 0.45f;
            case "noon": return 0.55f;
            default: return 0.50f;
        }
    }

    static void cook(Path hdr, Path out, String name) throws IOException {
        byte[] d = Files.readAllBytes(hdr);
        int p = 0;
        // header lines until blank line, then resolution line
        int i = indexOf(d, new byte[]{'\n', '\n'}) + 2;
        int j = i;
        while (d[j] != '\n') j++;
        String[] res = new String(d, i, j - i).trim().split("\\s+");
        int H = Integer.parseInt(res[1]), W = Integer.parseInt(res[3]);
        p = j + 1;

        float[] rgb = new float[W * H * 3];
        byte[][] ch = new byte[4][W];
        for (int y = 0; y < H; y++) {
            if (d[p] != 2 || d[p + 1] != 2) throw new IOException("unsupported RLE in " + hdr);
            p += 4;
            for (int c = 0; c < 4; c++) {
                int x = 0;
                while (x < W) {
                    int n = d[p++] & 0xFF;
                    if (n > 128) {
                        n -= 128;
                        byte v = d[p++];
                        for (int k = 0; k < n; k++) ch[c][x++] = v;
                    } else {
                        for (int k = 0; k < n; k++) ch[c][x++] = d[p++];
                    }
                }
            }
            for (int x = 0; x < W; x++) {
                int e = ch[3][x] & 0xFF;
                float f = e == 0 ? 0f : (float) Math.pow(2.0, e - 136);
                int o = (y * W + x) * 3;
                rgb[o] = (ch[0][x] & 0xFF) * f;
                rgb[o + 1] = (ch[1][x] & 0xFF) * f;
                rgb[o + 2] = (ch[2][x] & 0xFF) * f;
            }
        }

        // brightest spot: luminance-weighted direction of the top 0.02% pixels
        int n = W * H;
        float[] lum = new float[n];
        for (int k = 0; k < n; k++) lum[k] = 0.2126f * rgb[k * 3] + 0.7152f * rgb[k * 3 + 1] + 0.0722f * rgb[k * 3 + 2];
        float[] sorted = lum.clone();
        java.util.Arrays.sort(sorted);
        float thr = sorted[(int) (n * 0.9998)];
        double sx = 0, sy = 0, sz = 0;
        for (int y = 0; y < H; y++) {
            double theta = (0.5 - (y + 0.5) / H) * Math.PI;
            double ct = Math.cos(theta);
            for (int x = 0; x < W; x++) {
                float l = lum[y * W + x];
                if (l < thr) continue;
                double phi = ((x + 0.5) / W - 0.5) * 2 * Math.PI;
                sx += l * ct * Math.cos(phi);
                sy += l * ct * Math.sin(phi);
                sz += l * Math.sin(theta);
            }
        }
        float lightAz = (float) Math.atan2(sy, sx);
        float lightEl = (float) Math.atan2(sz, Math.sqrt(sx * sx + sy * sy));

        // horizon colour: mean radiance within +-6 degrees of the horizon, sun-side clipped
        double[] hs = new double[3];
        int hc = 0;
        for (int y = 0; y < H; y++) {
            double thetaDeg = (0.5 - (y + 0.5) / H) * 180.0;
            if (Math.abs(thetaDeg) > 6) continue;
            for (int x = 0; x < W; x++) {
                for (int c = 0; c < 3; c++) hs[c] += Math.min(rgb[(y * W + x) * 3 + c], 4f);
                hc++;
            }
        }

        float[] up = new float[(H / 2) * W / 4];
        int m = 0;
        for (int y = 0; y < H / 2; y++) for (int x = 0; x < W; x += 4) if (m < up.length) up[m++] = lum[y * W + x];
        java.util.Arrays.sort(up, 0, m);
        float median = Math.max(up[m / 2], 1e-6f);
        float exposure = targetMedian(name) / median;

        ByteBuffer bb = ByteBuffer.allocate(9 * 4 + n * 4).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(MAGIC).putInt(W).putInt(H).putFloat(lightAz).putFloat(lightEl);
        bb.putFloat((float) (hs[0] / hc)).putFloat((float) (hs[1] / hc)).putFloat((float) (hs[2] / hc)).putFloat(exposure);
        for (int k = 0; k < n; k++) bb.putInt(rgb9e5(rgb[k * 3], rgb[k * 3 + 1], rgb[k * 3 + 2]));
        Files.write(out, bb.array());
    }

    static int rgb9e5(float r, float g, float b) {
        final float max = 65408f;
        r = Math.max(0, Math.min(max, r));
        g = Math.max(0, Math.min(max, g));
        b = Math.max(0, Math.min(max, b));
        float maxc = Math.max(r, Math.max(g, b));
        if (maxc < 1e-9f) return 0;
        int exp = Math.max(-16, (int) Math.floor(Math.log(maxc) / Math.log(2.0))) + 1 + 15;
        double denom = Math.pow(2.0, exp - 15 - 9);
        int maxm = (int) Math.floor(maxc / denom + 0.5);
        if (maxm == 512) {
            denom *= 2;
            exp++;
        }
        int rm = (int) Math.floor(r / denom + 0.5), gm = (int) Math.floor(g / denom + 0.5), bm = (int) Math.floor(b / denom + 0.5);
        return (exp << 27) | (bm << 18) | (gm << 9) | rm;
    }

    private static int indexOf(byte[] d, byte[] pat) {
        outer:
        for (int i = 0; i < d.length - pat.length; i++) {
            for (int k = 0; k < pat.length; k++) if (d[i + k] != pat[k]) continue outer;
            return i;
        }
        throw new IllegalArgumentException("pattern not found");
    }
}
