package ca.artemis.game.physics;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.Arrays;

/**
 * World-space triangle cache gathered around the character. Triangles are double-sided for
 * collision (render meshes have one-sided gaps). Layout per triangle: 9 vertex floats,
 * 3 unit-normal floats, 6 bounds floats (min xyz, max xyz).
 */
public final class TriangleSoup {

    public float[] v = new float[9 * 1024];
    public float[] n = new float[3 * 1024];
    public float[] b = new float[6 * 1024];
    public int count;

    /** Region this soup was gathered for; queries outside need a re-gather. */
    public float minX, minY, minZ, maxX, maxY, maxZ;

    public void clear() {
        count = 0;
    }

    public void setRegion(float minX, float minY, float minZ, float maxX, float maxY, float maxZ) {
        this.minX = minX; this.minY = minY; this.minZ = minZ;
        this.maxX = maxX; this.maxY = maxY; this.maxZ = maxZ;
    }

    public boolean covers(float x0, float y0, float z0, float x1, float y1, float z1) {
        return count >= 0 && x0 >= minX && y0 >= minY && z0 >= minZ && x1 <= maxX && y1 <= maxY && z1 <= maxZ;
    }

    public void add(float ax, float ay, float az, float bx, float by, float bz, float cx, float cy, float cz) {
        float e1x = bx - ax, e1y = by - ay, e1z = bz - az;
        float e2x = cx - ax, e2y = cy - ay, e2z = cz - az;
        float nx = e1y * e2z - e1z * e2y, ny = e1z * e2x - e1x * e2z, nz = e1x * e2y - e1y * e2x;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-9f) return; // degenerate
        if ((count + 1) * 9 > v.length) {
            int cap = v.length * 2 / 9;
            v = Arrays.copyOf(v, cap * 9);
            n = Arrays.copyOf(n, cap * 3);
            b = Arrays.copyOf(b, cap * 6);
        }
        int o = count * 9;
        v[o] = ax; v[o + 1] = ay; v[o + 2] = az;
        v[o + 3] = bx; v[o + 4] = by; v[o + 5] = bz;
        v[o + 6] = cx; v[o + 7] = cy; v[o + 8] = cz;
        n[count * 3] = nx / len; n[count * 3 + 1] = ny / len; n[count * 3 + 2] = nz / len;
        int q = count * 6;
        b[q] = Math.min(ax, Math.min(bx, cx)); b[q + 1] = Math.min(ay, Math.min(by, cy)); b[q + 2] = Math.min(az, Math.min(bz, cz));
        b[q + 3] = Math.max(ax, Math.max(bx, cx)); b[q + 4] = Math.max(ay, Math.max(by, cy)); b[q + 5] = Math.max(az, Math.max(bz, cz));
        count++;
    }

    /** Convenience for tests: axis-aligned box from min to max corner (12 triangles). */
    public void addBox(float x0, float y0, float z0, float x1, float y1, float z1) {
        float[][] p = {
            {x0, y0, z0}, {x1, y0, z0}, {x1, y1, z0}, {x0, y1, z0},
            {x0, y0, z1}, {x1, y0, z1}, {x1, y1, z1}, {x0, y1, z1}};
        int[][] f = {{0, 1, 2, 3}, {4, 5, 6, 7}, {0, 1, 5, 4}, {1, 2, 6, 5}, {2, 3, 7, 6}, {3, 0, 4, 7}};
        for (int[] q : f) {
            addTri(p[q[0]], p[q[1]], p[q[2]]);
            addTri(p[q[0]], p[q[2]], p[q[3]]);
        }
    }

    public void addQuad(float ax, float ay, float az, float bx, float by, float bz,
                        float cx, float cy, float cz, float dx, float dy, float dz) {
        add(ax, ay, az, bx, by, bz, cx, cy, cz);
        add(ax, ay, az, cx, cy, cz, dx, dy, dz);
    }

    private void addTri(float[] a, float[] b, float[] c) {
        add(a[0], a[1], a[2], b[0], b[1], b[2], c[0], c[1], c[2]);
    }

    /** Write the soup as an OBJ mesh (3 verts per face, no sharing) for visual debugging. */
    public void dumpObj(String path) {
        try (PrintWriter w = new PrintWriter(path)) {
            for (int i = 0; i < count; i++) {
                for (int k = 0; k < 3; k++) {
                    w.printf(java.util.Locale.ROOT, "v %.4f %.4f %.4f%n",
                        v[i * 9 + k * 3], v[i * 9 + k * 3 + 1], v[i * 9 + k * 3 + 2]);
                }
            }
            for (int i = 0; i < count; i++) {
                w.printf("f %d %d %d%n", i * 3 + 1, i * 3 + 2, i * 3 + 3);
            }
            System.out.println("[phys] soup dumped to " + path + " (" + count + " triangles)");
        } catch (IOException e) {
            System.out.println("[phys] soup dump failed: " + e.getMessage());
        }
    }
}
