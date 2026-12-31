package ca.artemis.cook;

import ca.artemis.game.world.ObjMesh;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Bakes an octahedral impostor atlas for a mesh with a CPU rasterizer.
 *
 * Frame layout (must match world.vert / world.frag impostor path):
 *  - local mesh space, +Y is up (Gothic 3 meshes are y-up before the instance matrix)
 *  - view direction d = unit vector from mesh center toward the viewer
 *  - octahedral coords from (a,b,c) = (d.x, d.z, d.y) so the pole is local +Y
 *  - GRID x GRID frames, frame (fx,fy) is the view along decode(fx/(GRID-1), fy/(GRID-1))
 *  - per frame: right = normalize(cross(Y, d)) (fallback +X at the poles), up = cross(d, right)
 *  - orthographic projection spanning [-R, R] on both axes, image row 0 = +up
 */
public final class ImpostorBaker {
    public static final int GRID = 8;
    public static final int TILE = 128;
    private static final int SS = 2; // supersampling factor per axis

    public static final class Result {
        public final int[] argb; // GRID*TILE square atlas
        public final float[] center;
        public final float radius;

        Result(int[] argb, float[] center, float radius) {
            this.argb = argb;
            this.center = center;
            this.radius = radius;
        }
    }

    public static final class Tex {
        final int w, h;
        final int[] argb;

        Tex(BufferedImage img) {
            w = img.getWidth();
            h = img.getHeight();
            argb = img.getRGB(0, 0, w, h, null, 0, w);
        }
    }

    private final Path texDir;
    private final Map<String, String> texByMat;
    private final Map<String, float[]> blendByMat;
    private final Map<String, Tex> cache = new HashMap<>();

    public ImpostorBaker(Path texDir, Map<String, String> texByMat, Map<String, float[]> blendByMat) {
        this.texDir = texDir;
        this.texByMat = texByMat;
        this.blendByMat = blendByMat;
    }

    private Tex texFor(String material) {
        String base = texByMat.get(material);
        if (base == null) return null;
        return cache.computeIfAbsent(base, b -> {
            try {
                Path p = texDir.resolve(b + ".png");
                return Files.exists(p) ? new Tex(ImageIO.read(p.toFile())) : null;
            } catch (IOException e) {
                return null;
            }
        });
    }

    /** octahedral decode: (u,v) in [0,1] -> unit direction in (a,b,c) = (x, z, y-up) space. */
    static float[] decode(float u, float v) {
        float px = u * 2 - 1, py = v * 2 - 1;
        float a = px, b = py, c = 1 - Math.abs(px) - Math.abs(py);
        if (c < 0) {
            float na = (1 - Math.abs(b)) * Math.signum(a == 0 ? 1 : a);
            float nb = (1 - Math.abs(a)) * Math.signum(b == 0 ? 1 : b);
            a = na;
            b = nb;
        }
        float len = (float) Math.sqrt(a * a + b * b + c * c);
        a /= len; b /= len; c /= len;
        // (a,b,c) = (d.x, d.z, d.y)
        return new float[]{a, c, b};
    }

    public Result bake(ObjMesh m) {
        int vc = m.vertices.length / 12;
        float[] mn = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE};
        float[] mx = {-Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (int v = 0; v < vc; v++) {
            for (int k = 0; k < 3; k++) {
                mn[k] = Math.min(mn[k], m.vertices[v * 12 + k]);
                mx[k] = Math.max(mx[k], m.vertices[v * 12 + k]);
            }
        }
        float[] c = {(mn[0] + mx[0]) / 2, (mn[1] + mx[1]) / 2, (mn[2] + mx[2]) / 2};
        float r2 = 0;
        for (int v = 0; v < vc; v++) {
            float dx = m.vertices[v * 12] - c[0], dy = m.vertices[v * 12 + 1] - c[1], dz = m.vertices[v * 12 + 2] - c[2];
            r2 = Math.max(r2, dx * dx + dy * dy + dz * dz);
        }
        float R = (float) Math.sqrt(r2) * 1.02f;

        int atlasSize = GRID * TILE;
        int[] atlas = new int[atlasSize * atlasSize];
        int S = TILE * SS;
        float[] depth = new float[S * S];
        float[] cr = new float[S * S], cg = new float[S * S], cb = new float[S * S];
        boolean[] cover = new boolean[S * S];

        // per range: texture + alpha mode
        Tex[] rangeTex = new Tex[m.ranges.length];
        float[] rangeRef = new float[m.ranges.length];
        for (int i = 0; i < m.ranges.length; i++) {
            String mat = m.ranges[i].material;
            rangeTex[i] = texFor(mat);
            float[] bm = blendByMat.get(mat);
            rangeRef[i] = bm != null && bm[0] == 1f ? bm[1] / 255f : (bm != null && (bm[0] == 2f || bm[0] == 4f || bm[0] == 5f) ? 0.5f : -1f);
        }

        for (int fy = 0; fy < GRID; fy++) {
            for (int fx = 0; fx < GRID; fx++) {
                float[] d = decode(fx / (float) (GRID - 1), fy / (float) (GRID - 1));
                float[] right = frameRight(d);
                float[] up = cross(d, right);
                java.util.Arrays.fill(depth, -Float.MAX_VALUE);
                java.util.Arrays.fill(cover, false);

                for (int ri = 0; ri < m.ranges.length; ri++) {
                    ObjMesh.MaterialRange rg = m.ranges[ri];
                    Tex tx = rangeTex[ri];
                    float ref = rangeRef[ri];
                    for (int t = rg.firstIndex; t + 2 < rg.firstIndex + rg.indexCount; t += 3) {
                        int i0 = m.indices[t], i1 = m.indices[t + 1], i2 = m.indices[t + 2];
                        float[] sx = new float[3], sy = new float[3], sz = new float[3];
                        float[] u = new float[3], vv = new float[3], ao = new float[3];
                        int[] ids = {i0, i1, i2};
                        for (int k = 0; k < 3; k++) {
                            int o = ids[k] * 12;
                            float px = m.vertices[o] - c[0], py = m.vertices[o + 1] - c[1], pz = m.vertices[o + 2] - c[2];
                            float x = (px * right[0] + py * right[1] + pz * right[2]) / R;
                            float y = (px * up[0] + py * up[1] + pz * up[2]) / R;
                            sx[k] = (x * 0.5f + 0.5f) * S;
                            sy[k] = (0.5f - y * 0.5f) * S;
                            sz[k] = px * d[0] + py * d[1] + pz * d[2];
                            u[k] = m.vertices[o + 6];
                            vv[k] = m.vertices[o + 7];
                            ao[k] = m.vertices[o + 11];
                        }
                        float area = (sx[1] - sx[0]) * (sy[2] - sy[0]) - (sx[2] - sx[0]) * (sy[1] - sy[0]);
                        if (Math.abs(area) < 1e-9f) continue;
                        int x0 = Math.max(0, (int) Math.floor(Math.min(sx[0], Math.min(sx[1], sx[2]))));
                        int x1 = Math.min(S - 1, (int) Math.ceil(Math.max(sx[0], Math.max(sx[1], sx[2]))));
                        int y0 = Math.max(0, (int) Math.floor(Math.min(sy[0], Math.min(sy[1], sy[2]))));
                        int y1 = Math.min(S - 1, (int) Math.ceil(Math.max(sy[0], Math.max(sy[1], sy[2]))));
                        float inv = 1f / area;
                        for (int py = y0; py <= y1; py++) {
                            for (int px = x0; px <= x1; px++) {
                                float cx = px + 0.5f, cy = py + 0.5f;
                                float w0 = ((sx[1] - cx) * (sy[2] - cy) - (sx[2] - cx) * (sy[1] - cy)) * inv;
                                float w1 = ((sx[2] - cx) * (sy[0] - cy) - (sx[0] - cx) * (sy[2] - cy)) * inv;
                                float w2 = 1f - w0 - w1;
                                if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                                float z = w0 * sz[0] + w1 * sz[1] + w2 * sz[2];
                                int idx = py * S + px;
                                if (z <= depth[idx]) continue;
                                float r = 0.63f, g = 0.63f, b = 0.63f, a = 1f;
                                if (tx != null) {
                                    float uu = w0 * u[0] + w1 * u[1] + w2 * u[2];
                                    float v2 = w0 * vv[0] + w1 * vv[1] + w2 * vv[2];
                                    int tx0 = Math.floorMod((int) Math.floor(uu * tx.w), tx.w);
                                    int ty0 = Math.floorMod((int) Math.floor((1f - v2) * tx.h), tx.h);
                                    int p = tx.argb[ty0 * tx.w + tx0];
                                    a = ((p >>> 24) & 0xFF) / 255f;
                                    r = ((p >> 16) & 0xFF) / 255f;
                                    g = ((p >> 8) & 0xFF) / 255f;
                                    b = (p & 0xFF) / 255f;
                                }
                                if (ref >= 0 && a < ref) continue;
                                float occ = w0 * ao[0] + w1 * ao[1] + w2 * ao[2];
                                occ = Math.max(0.25f, Math.min(1f, occ));
                                depth[idx] = z;
                                cover[idx] = true;
                                cr[idx] = r * occ; cg[idx] = g * occ; cb[idx] = b * occ;
                            }
                        }
                    }
                }
                // downsample SSxSS -> TILE, alpha = coverage fraction, rgb averaged over covered samples
                for (int ty = 0; ty < TILE; ty++) {
                    for (int tx2 = 0; tx2 < TILE; tx2++) {
                        float r = 0, g = 0, b = 0;
                        int n = 0;
                        for (int sy2 = 0; sy2 < SS; sy2++) {
                            for (int sx2 = 0; sx2 < SS; sx2++) {
                                int idx = (ty * SS + sy2) * S + tx2 * SS + sx2;
                                if (cover[idx]) { r += cr[idx]; g += cg[idx]; b += cb[idx]; n++; }
                            }
                        }
                        int ax = fx * TILE + tx2, ay = fy * TILE + ty;
                        if (n == 0) { atlas[ay * atlasSize + ax] = 0; continue; }
                        int A = Math.round(255f * n / (SS * SS));
                        int R8 = Math.min(255, Math.round(255f * r / n));
                        int G8 = Math.min(255, Math.round(255f * g / n));
                        int B8 = Math.min(255, Math.round(255f * b / n));
                        atlas[ay * atlasSize + ax] = (A << 24) | (R8 << 16) | (G8 << 8) | B8;
                    }
                }
                dilate(atlas, atlasSize, fx * TILE, fy * TILE, TILE, 4);
            }
        }
        return new Result(atlas, c, R);
    }

    /** copy rgb of covered pixels into neighbouring transparent pixels (alpha stays 0) to avoid dark fringes under filtering. */
    private static void dilate(int[] a, int size, int ox, int oy, int tile, int passes) {
        for (int pass = 0; pass < passes; pass++) {
            int[] snap = new int[tile * tile];
            for (int y = 0; y < tile; y++) System.arraycopy(a, (oy + y) * size + ox, snap, y * tile, tile);
            for (int y = 0; y < tile; y++) {
                for (int x = 0; x < tile; x++) {
                    if ((snap[y * tile + x] >>> 24) != 0) continue;
                    int found = 0;
                    outer:
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = x + dx, ny = y + dy;
                            if (nx < 0 || ny < 0 || nx >= tile || ny >= tile) continue;
                            int p = snap[ny * tile + nx];
                            if ((p >>> 24) != 0) { found = p & 0x00FFFFFF; break outer; }
                        }
                    }
                    if (found != 0) a[(oy + y) * size + ox + x] = found; // alpha 0, rgb filled
                }
            }
        }
    }

    static float[] frameRight(float[] d) {
        // cross(Y, d) = (d.z, 0, -d.x)
        float rx = d[2], rz = -d[0];
        float len = (float) Math.sqrt(rx * rx + rz * rz);
        if (len < 1e-4f) return new float[]{1, 0, 0};
        return new float[]{rx / len, 0, rz / len};
    }

    static float[] cross(float[] a, float[] b) {
        return new float[]{a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
    }

    public static void writePng(int[] argb, int size, Path out) throws IOException {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        img.setRGB(0, 0, size, size, argb, 0, size);
        ImageIO.write(img, "png", out.toFile());
    }
}
