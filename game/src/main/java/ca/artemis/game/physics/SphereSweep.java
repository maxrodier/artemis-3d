package ca.artemis.game.physics;

/**
 * Swept sphere vs triangle (Fauerby-style: face, vertex and edge contacts) plus closest-point
 * queries for depenetration. Triangles are treated as double-sided.
 */
public final class SphereSweep {

    private SphereSweep() {}

    public static final class Hit {
        public float t = 1f;          // fraction of the displacement at first contact
        public float nx, ny, nz;      // unit contact normal, from the triangle toward the sphere
        public int tri = -1;          // triangle index of the contact
        public void reset() { t = 1f; nx = 0; ny = 0; nz = 0; tri = -1; }
    }

    private static final double EPS = 1e-9;

    /**
     * Sweep a sphere of radius r from c by displacement v against triangle tri of the soup.
     * Updates hit if an earlier contact than hit.t is found. Returns true if updated.
     */
    public static boolean sweep(double cx, double cy, double cz, double vx, double vy, double vz, double r,
                                TriangleSoup s, int tri, Hit hit) {
        int o = tri * 9;
        double ax = s.v[o], ay = s.v[o + 1], az = s.v[o + 2];
        double bx = s.v[o + 3], by = s.v[o + 4], bz = s.v[o + 5];
        double qx = s.v[o + 6], qy = s.v[o + 7], qz = s.v[o + 8];
        double nx = s.n[tri * 3], ny = s.n[tri * 3 + 1], nz = s.n[tri * 3 + 2];

        double sd = nx * (cx - ax) + ny * (cy - ay) + nz * (cz - az);
        if (sd < 0) { nx = -nx; ny = -ny; nz = -nz; sd = -sd; }
        double ndv = nx * vx + ny * vy + nz * vz;
        double best = hit.t;
        double bnx = 0, bny = 0, bnz = 0;
        boolean found = false;

        // face contact: only when approaching the plane from its front and not already inside the slab
        if (ndv < -EPS && sd >= r - 1e-3) {
            double t0 = Math.max(0.0, (r - sd) / ndv);
            if (t0 < best) {
                double px = cx + vx * t0 - nx * r, py = cy + vy * t0 - ny * r, pz = cz + vz * t0 - nz * r;
                if (inTriangle(px, py, pz, ax, ay, az, bx, by, bz, qx, qy, qz, nx, ny, nz)) {
                    best = t0; bnx = nx; bny = ny; bnz = nz; found = true;
                }
            }
        }

        if (!found) {
            double vv = vx * vx + vy * vy + vz * vz;
            if (vv < 1e-14) return false;
            double[] pts = {ax, ay, az, bx, by, bz, qx, qy, qz};
            for (int i = 0; i < 3; i++) {
                double px = pts[i * 3], py = pts[i * 3 + 1], pz = pts[i * 3 + 2];
                double dx = cx - px, dy = cy - py, dz = cz - pz;
                double a = vv;
                double b = 2 * (vx * dx + vy * dy + vz * dz);
                double c = dx * dx + dy * dy + dz * dz - r * r;
                double t = lowestRoot(a, b, c, best);
                if (t >= 0 && t < best) {
                    best = t;
                    double hx = cx + vx * t - px, hy = cy + vy * t - py, hz = cz + vz * t - pz;
                    double l = Math.sqrt(hx * hx + hy * hy + hz * hz);
                    bnx = hx / l; bny = hy / l; bnz = hz / l; found = true;
                }
            }
            for (int i = 0; i < 3; i++) {
                int j = (i + 1) % 3;
                double p1x = pts[i * 3], p1y = pts[i * 3 + 1], p1z = pts[i * 3 + 2];
                double ex = pts[j * 3] - p1x, ey = pts[j * 3 + 1] - p1y, ez = pts[j * 3 + 2] - p1z;
                double btx = p1x - cx, bty = p1y - cy, btz = p1z - cz;
                double edgeSq = ex * ex + ey * ey + ez * ez;
                if (edgeSq < EPS) continue;
                double edv = ex * vx + ey * vy + ez * vz;
                double edb = ex * btx + ey * bty + ez * btz;
                double a = edgeSq * -vv + edv * edv;
                double b = edgeSq * (2 * (vx * btx + vy * bty + vz * btz)) - 2 * edv * edb;
                double c = edgeSq * (r * r - (btx * btx + bty * bty + btz * btz)) + edb * edb;
                if (Math.abs(a) < 1e-12) continue; // moving parallel to the edge
                double t = lowestRoot(a, b, c, best);
                if (t >= 0 && t < best) {
                    double f = (edv * t - edb) / edgeSq;
                    if (f >= 0 && f <= 1) {
                        double hx = cx + vx * t - (p1x + ex * f);
                        double hy = cy + vy * t - (p1y + ey * f);
                        double hz = cz + vz * t - (p1z + ez * f);
                        double l = Math.sqrt(hx * hx + hy * hy + hz * hz);
                        if (l > 1e-9) {
                            best = t; bnx = hx / l; bny = hy / l; bnz = hz / l; found = true;
                        }
                    }
                }
            }
        }
        if (!found) return false;
        hit.t = (float) best;
        hit.nx = (float) bnx; hit.ny = (float) bny; hit.nz = (float) bnz;
        hit.tri = tri;
        return true;
    }

    /** Smallest root of a t^2 + b t + c = 0 in [0, max), or -1. */
    private static double lowestRoot(double a, double b, double c, double max) {
        double det = b * b - 4 * a * c;
        if (det < 0) return -1;
        double sq = Math.sqrt(det);
        double r1 = (-b - sq) / (2 * a), r2 = (-b + sq) / (2 * a);
        if (r1 > r2) { double t = r1; r1 = r2; r2 = t; }
        if (r1 >= 0 && r1 < max) return r1;
        if (r2 >= 0 && r2 < max) return r2;
        return -1;
    }

    private static boolean inTriangle(double px, double py, double pz, double ax, double ay, double az,
                                      double bx, double by, double bz, double cx, double cy, double cz,
                                      double nx, double ny, double nz) {
        // same-side test against each edge using the plane normal
        return side(ax, ay, az, bx, by, bz, px, py, pz, nx, ny, nz)
            && side(bx, by, bz, cx, cy, cz, px, py, pz, nx, ny, nz)
            && side(cx, cy, cz, ax, ay, az, px, py, pz, nx, ny, nz);
    }

    private static boolean side(double ax, double ay, double az, double bx, double by, double bz,
                                double px, double py, double pz, double nx, double ny, double nz) {
        double ex = bx - ax, ey = by - ay, ez = bz - az;
        double dx = px - ax, dy = py - ay, dz = pz - az;
        double cx = ey * dz - ez * dy, cy = ez * dx - ex * dz, cz = ex * dy - ey * dx;
        return cx * nx + cy * ny + cz * nz >= -1e-6;
    }

    /**
     * Closest point on triangle to p (Ericson). Writes xyz into out and returns squared distance.
     * Winding-independent because the triangle is only used for point projection.
     */
    public static double closestPoint(double px, double py, double pz, TriangleSoup s, int tri, double[] out) {
        int o = tri * 9;
        double ax = s.v[o], ay = s.v[o + 1], az = s.v[o + 2];
        double bx = s.v[o + 3], by = s.v[o + 4], bz = s.v[o + 5];
        double cx = s.v[o + 6], cy = s.v[o + 7], cz = s.v[o + 8];
        double abx = bx - ax, aby = by - ay, abz = bz - az;
        double acx = cx - ax, acy = cy - ay, acz = cz - az;
        double apx = px - ax, apy = py - ay, apz = pz - az;
        double d1 = abx * apx + aby * apy + abz * apz, d2 = acx * apx + acy * apy + acz * apz;
        double rx, ry, rz;
        if (d1 <= 0 && d2 <= 0) { rx = ax; ry = ay; rz = az; }
        else {
            double bpx = px - bx, bpy = py - by, bpz = pz - bz;
            double d3 = abx * bpx + aby * bpy + abz * bpz, d4 = acx * bpx + acy * bpy + acz * bpz;
            if (d3 >= 0 && d4 <= d3) { rx = bx; ry = by; rz = bz; }
            else {
                double vc = d1 * d4 - d3 * d2;
                if (vc <= 0 && d1 >= 0 && d3 <= 0) {
                    double v = d1 / (d1 - d3);
                    rx = ax + abx * v; ry = ay + aby * v; rz = az + abz * v;
                } else {
                    double cpx = px - cx, cpy = py - cy, cpz = pz - cz;
                    double d5 = abx * cpx + aby * cpy + abz * cpz, d6 = acx * cpx + acy * cpy + acz * cpz;
                    if (d6 >= 0 && d5 <= d6) { rx = cx; ry = cy; rz = cz; }
                    else {
                        double vb = d5 * d2 - d1 * d6;
                        if (vb <= 0 && d2 >= 0 && d6 <= 0) {
                            double w = d2 / (d2 - d6);
                            rx = ax + acx * w; ry = ay + acy * w; rz = az + acz * w;
                        } else {
                            double va = d3 * d6 - d5 * d4;
                            if (va <= 0 && (d4 - d3) >= 0 && (d5 - d6) >= 0) {
                                double w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
                                rx = bx + (cx - bx) * w; ry = by + (cy - by) * w; rz = bz + (cz - bz) * w;
                            } else {
                                double denom = 1.0 / (va + vb + vc);
                                double v = vb * denom, w = vc * denom;
                                rx = ax + abx * v + acx * w; ry = ay + aby * v + acy * w; rz = az + abz * v + acz * w;
                            }
                        }
                    }
                }
            }
        }
        out[0] = rx; out[1] = ry; out[2] = rz;
        double dx = px - rx, dy = py - ry, dz = pz - rz;
        return dx * dx + dy * dy + dz * dz;
    }
}
