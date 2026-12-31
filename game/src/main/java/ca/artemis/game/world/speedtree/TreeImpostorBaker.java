package ca.artemis.game.world.speedtree;

/**
 * CPU baker for Adanos-style tree impostor atlases: 8 evenly spaced horizontal orthographic
 * views, 256x256 tiles, 2048x256 RGBA atlas (sRGB bytes, alpha = coverage).
 *
 * Conventions (shared with world.vert's card path), in tree-local space (y up):
 *  - view i looks from t = (sin(i*pi/4), 0, cos(i*pi/4)) toward the tree
 *  - image right = (t.z, 0, -t.x) = normalize(cross(up, t)), row 0 = top
 *  - leaf cards are rebuilt around their centre with the same per-tree yaw/pitch axes the
 *    runtime uses, from camera forward f = -t (so they face the bake camera).
 */
public final class TreeImpostorBaker {
    public static final int FRAMES = 8, TILE = 256, SS = 2;
    public static final int ATLAS_W = FRAMES * TILE, ATLAS_H = TILE;

    /** One drawable range of the source mesh. */
    public static final class Range {
        public SptRuntimeTree.Part part;
        public boolean leaf;
        public int[] texture;      // ARGB, null = flat grey
        public int texW, texH;
        public float alphaRef;     // <= 0: opaque
    }

    public static final class Result {
        public int[] argb;
        public float halfWidth, halfHeight, centerY;
    }

    /** Card extents in tree-local units from a mesh's vertices (leaves bounded by centre + corner offset length). */
    public static float[] extents(SptRuntimeTree.Part[] parts, boolean[] leaf) {
        float radial = 0f, minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int p = 0; p < parts.length; p++) {
            SptRuntimeTree.Part part = parts[p];
            for (int v = 0; v < part.positions.length / 3; v++) {
                float x = part.positions[v * 3], y = part.positions[v * 3 + 1], z = part.positions[v * 3 + 2];
                float reach = 0f;
                if (leaf[p]) {
                    float cx = part.centers[v * 3], cy = part.centers[v * 3 + 1], cz = part.centers[v * 3 + 2];
                    float ox = x - cx, oy = y - cy, oz = z - cz;
                    reach = (float) Math.sqrt(ox * ox + oy * oy + oz * oz);
                    x = cx; y = cy; z = cz;
                }
                radial = Math.max(radial, (float) Math.hypot(x, z) + reach);
                minY = Math.min(minY, y - reach);
                maxY = Math.max(maxY, y + reach);
            }
        }
        return new float[] {radial * 1.02f, (maxY - minY) * 0.5f * 1.02f, (maxY + minY) * 0.5f};
    }

    public static Result bake(Range[] ranges, float halfW, float halfH, float cy) {
        Result res = new Result();
        res.halfWidth = halfW; res.halfHeight = halfH; res.centerY = cy;
        res.argb = new int[ATLAS_W * ATLAS_H];
        int S = TILE * SS;
        float[] depth = new float[S * S], cr = new float[S * S], cg = new float[S * S], cb = new float[S * S];
        boolean[] cover = new boolean[S * S];
        for (int f = 0; f < FRAMES; f++) {
            double th = f * 2.0 * Math.PI / FRAMES;
            float tx = (float) Math.sin(th), tz = (float) Math.cos(th);
            float rx = tz, rz = -tx;
            // runtime leaf axes for camera forward (-t): yaw = -atan2(f.z, f.x), pitch = 0
            double yaw = -Math.atan2(-tz, -tx);
            float cyw = (float) Math.cos(yaw), syw = (float) Math.sin(yaw);
            float[] axX = {cyw, 0, -syw}, axY = {0, 1, 0}, axZ = {syw, 0, cyw};
            java.util.Arrays.fill(depth, -Float.MAX_VALUE);
            java.util.Arrays.fill(cover, false);
            for (Range rg : ranges) {
                SptRuntimeTree.Part part = rg.part;
                int vc = part.positions.length / 3;
                float[] sx = new float[vc], sy = new float[vc], sz = new float[vc];
                for (int v = 0; v < vc; v++) {
                    float x = part.positions[v * 3], y = part.positions[v * 3 + 1], z = part.positions[v * 3 + 2];
                    if (rg.leaf) {
                        float cx = part.centers[v * 3], cyv = part.centers[v * 3 + 1], cz = part.centers[v * 3 + 2];
                        float ox = x - cx, oy = y - cyv, oz = z - cz;
                        x = cx + axX[0] * ox + axY[0] * oy + axZ[0] * oz;
                        y = cyv + axX[1] * ox + axY[1] * oy + axZ[1] * oz;
                        z = cz + axX[2] * ox + axY[2] * oy + axZ[2] * oz;
                    }
                    float px = (x * rx + z * rz) / halfW;
                    float py = (y - cy) / halfH;
                    sx[v] = (px * 0.5f + 0.5f) * S;
                    sy[v] = (0.5f - py * 0.5f) * S;
                    sz[v] = x * tx + z * tz;
                }
                for (int t = 0; t + 2 < part.indices.length; t += 3) {
                    int[] id = {part.indices[t], part.indices[t + 1], part.indices[t + 2]};
                    float area = (sx[id[1]] - sx[id[0]]) * (sy[id[2]] - sy[id[0]]) - (sx[id[2]] - sx[id[0]]) * (sy[id[1]] - sy[id[0]]);
                    if (Math.abs(area) < 1e-9f) continue;
                    float minX = Math.min(sx[id[0]], Math.min(sx[id[1]], sx[id[2]])), maxX = Math.max(sx[id[0]], Math.max(sx[id[1]], sx[id[2]]));
                    float minYs = Math.min(sy[id[0]], Math.min(sy[id[1]], sy[id[2]])), maxYs = Math.max(sy[id[0]], Math.max(sy[id[1]], sy[id[2]]));
                    int x0 = Math.max(0, (int) Math.floor(minX)), x1 = Math.min(S - 1, (int) Math.ceil(maxX));
                    int y0 = Math.max(0, (int) Math.floor(minYs)), y1 = Math.min(S - 1, (int) Math.ceil(maxYs));
                    float inv = 1f / area;
                    for (int py = y0; py <= y1; py++) {
                        for (int px = x0; px <= x1; px++) {
                            float cx = px + 0.5f, cyy = py + 0.5f;
                            float w0 = ((sx[id[1]] - cx) * (sy[id[2]] - cyy) - (sx[id[2]] - cx) * (sy[id[1]] - cyy)) * inv;
                            float w1 = ((sx[id[2]] - cx) * (sy[id[0]] - cyy) - (sx[id[0]] - cx) * (sy[id[2]] - cyy)) * inv;
                            float w2 = 1f - w0 - w1;
                            if (w0 < 0 || w1 < 0 || w2 < 0) continue;
                            float z = w0 * sz[id[0]] + w1 * sz[id[1]] + w2 * sz[id[2]];
                            int idx = py * S + px;
                            if (z <= depth[idx]) continue;
                            float r = 0.63f, g = 0.63f, b = 0.63f, a = 1f;
                            if (rg.texture != null) {
                                float u = w0 * part.uvs[id[0] * 2] + w1 * part.uvs[id[1] * 2] + w2 * part.uvs[id[2] * 2];
                                float vv = w0 * part.uvs[id[0] * 2 + 1] + w1 * part.uvs[id[1] * 2 + 1] + w2 * part.uvs[id[2] * 2 + 1];
                                int texX = Math.min(rg.texW - 1, (int) (mirror(u) * rg.texW));
                                int texY = Math.min(rg.texH - 1, (int) (mirror(1f - vv) * rg.texH));
                                int p = rg.texture[texY * rg.texW + texX];
                                a = ((p >>> 24) & 0xFF) / 255f;
                                r = ((p >> 16) & 0xFF) / 255f; g = ((p >> 8) & 0xFF) / 255f; b = (p & 0xFF) / 255f;
                            }
                            if (rg.alphaRef > 0f && a <= rg.alphaRef) continue;
                            float shade = w0 * part.shades[id[0]] + w1 * part.shades[id[1]] + w2 * part.shades[id[2]];
                            depth[idx] = z; cover[idx] = true;
                            cr[idx] = r * shade; cg[idx] = g * shade; cb[idx] = b * shade;
                        }
                    }
                }
            }
            for (int ty = 0; ty < TILE; ty++) {
                for (int tx2 = 0; tx2 < TILE; tx2++) {
                    float r = 0, g = 0, b = 0;
                    int n = 0;
                    for (int j = 0; j < SS; j++) {
                        for (int i = 0; i < SS; i++) {
                            int idx = (ty * SS + j) * S + tx2 * SS + i;
                            if (cover[idx]) { r += cr[idx]; g += cg[idx]; b += cb[idx]; n++; }
                        }
                    }
                    int at = ty * ATLAS_W + f * TILE + tx2;
                    if (n == 0) { res.argb[at] = 0; continue; }
                    int A = Math.round(255f * n / (SS * SS));
                    res.argb[at] = A << 24 | Math.min(255, Math.round(255f * r / n)) << 16
                        | Math.min(255, Math.round(255f * g / n)) << 8 | Math.min(255, Math.round(255f * b / n));
                }
            }
            dilate(res.argb, f * TILE, 6);
        }
        return res;
    }

    private static float mirror(float u) {
        float m = u - 2f * (float) Math.floor(u / 2f);
        return m > 1f ? 2f - m : m;
    }

    /** Spread colour into transparent neighbours (alpha stays 0) so filtering has no dark fringes. */
    private static void dilate(int[] a, int ox, int passes) {
        for (int pass = 0; pass < passes; pass++) {
            int[] snap = new int[TILE * TILE];
            for (int y = 0; y < TILE; y++) System.arraycopy(a, y * ATLAS_W + ox, snap, y * TILE, TILE);
            for (int y = 0; y < TILE; y++) {
                for (int x = 0; x < TILE; x++) {
                    if ((snap[y * TILE + x] >>> 24) != 0) continue;
                    int found = 0;
                    search:
                    for (int dy = -1; dy <= 1; dy++) {
                        for (int dx = -1; dx <= 1; dx++) {
                            int nx = x + dx, ny = y + dy;
                            if (nx < 0 || ny < 0 || nx >= TILE || ny >= TILE) continue;
                            int p = snap[ny * TILE + nx];
                            if ((p >>> 24) != 0) { found = p & 0x00FFFFFF; break search; }
                        }
                    }
                    if (found != 0) a[y * ATLAS_W + ox + x] = found;
                }
            }
        }
    }
}
