package ca.artemis.game.physics;

/**
 * Capsule move-and-slide over a {@link TriangleSoup}. The capsule is approximated by a stack of
 * spheres (spacing below the radius, so no thin geometry slips between them). Handles wall
 * sliding with crease resolution, step-up, walkable-slope limits, ground snapping, ceilings and
 * depenetration. Zero allocation per step.
 */
public final class CharacterMover {

    /** Default human-sized capsule; creatures pass their own size to the constructor. */
    public static final float RADIUS = 0.35f;
    public static final float HEIGHT = 1.8f;
    public static final float STEP_HEIGHT = 0.45f;
    public static final float GRAVITY = 18f;
    public static final float TERMINAL = 40f;
    /** Walkable if the contact normal's z is at least cos(50 degrees). */
    public static final float WALK_COS = 0.6428f;
    private static final float SKIN = 0.004f;
    /** Verbose per-event diagnostics (step-up accept/reject, landing), off in normal play. */
    public static final boolean DEBUG = Boolean.getBoolean("artemis.physicsDebug");

    private final float radius, height, stepH;
    private final float[] offsets;

    private final TriangleSoup soup;
    private final SphereSweep.Hit hit = new SphereSweep.Hit();
    private final SphereSweep.Hit best = new SphereSweep.Hit();
    private final double[] cp = new double[3];

    // result of the last slideMove
    private float lastGroundNz;
    private boolean lastGroundContact;
    private float lastCeilNz;
    private float firstWallNx, firstWallNy;
    private boolean firstWall;
    private float movedH;

    public CharacterMover(TriangleSoup soup) {
        this(soup, RADIUS, HEIGHT, STEP_HEIGHT);
    }

    /** Capsule of the given size; the sphere stack is spaced at most 0.8 radius apart. */
    public CharacterMover(TriangleSoup soup, float radius, float height, float stepHeight) {
        this.soup = soup;
        this.radius = radius; this.height = Math.max(height, 2 * radius); this.stepH = stepHeight;
        int n = Math.max(2, (int) Math.ceil((this.height - 2 * radius) / (0.8f * radius)) + 1);
        offsets = new float[n];
        for (int k = 0; k < n; k++) offsets[k] = radius + k * (this.height - 2 * radius) / (n - 1);
    }

    public float radius() { return radius; }
    public float height() { return height; }

    /** Capsule swept bounds against the soup: true if the soup covers the area (with margin). */
    public boolean covered(CharacterBody b, float margin) {
        return soup.covers(b.x - margin, b.y - margin, b.z - margin, b.x + margin, b.y + margin, b.z + height + margin);
    }

    /**
     * Ground test for the best contact. Edge/vertex contacts of a sphere have tilted normals even
     * on flat floors (standing near a ledge lip), so those are judged by the triangle's own normal.
     */
    private boolean walkableHit() {
        if (best.nz >= WALK_COS) return true;
        return best.tri >= 0 && best.nz > 0.2f && Math.abs(soup.n[best.tri * 3 + 2]) >= WALK_COS;
    }

    // ---------------------------------------------------------------- core sweeps

    /** Sweep the whole capsule from (x,y,z) by (vx,vy,vz); fills 'best'. Returns fraction in [0,1]. */
    private float sweepAll(float x, float y, float z, float vx, float vy, float vz) {
        best.reset();
        float minX = Math.min(x, x + vx) - radius - 0.01f, maxX = Math.max(x, x + vx) + radius + 0.01f;
        float minY = Math.min(y, y + vy) - radius - 0.01f, maxY = Math.max(y, y + vy) + radius + 0.01f;
        float minZ = Math.min(z, z + vz) - 0.01f, maxZ = Math.max(z, z + vz) + height + 0.01f;
        for (int t = 0; t < soup.count; t++) {
            int q = t * 6;
            if (soup.b[q] > maxX || soup.b[q + 3] < minX || soup.b[q + 1] > maxY || soup.b[q + 4] < minY
                || soup.b[q + 2] > maxZ || soup.b[q + 5] < minZ) continue;
            for (int i = 0; i < offsets.length; i++) {
                if (SphereSweep.sweep(x, y, z + offsets[i], vx, vy, vz, radius, soup, t, best)) {
                    // best already updated in place
                }
            }
        }
        return best.t;
    }

    /**
     * Move-and-slide: up to 4 iterations, crease-aware. In groundedMode steep upward-facing
     * contacts are treated as vertical walls so the capsule is never lifted up steep slopes.
     * Returns the new position via the body; records ground/ceiling/wall contacts.
     */
    private void slideMove(CharacterBody b, float dx, float dy, float dz, boolean groundedMode) {
        float rx = dx, ry = dy, rz = dz;
        float px = 0, py = 0, pz = 0;
        boolean havePrev = false;
        lastGroundContact = false; lastGroundNz = 0; lastCeilNz = 0; firstWall = false;
        float startX = b.x, startY = b.y;
        for (int it = 0; it < 4; it++) {
            float len = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
            if (len < 1e-6f) break;
            float t = sweepAll(b.x, b.y, b.z, rx, ry, rz);
            if (t >= 1f) { b.x += rx; b.y += ry; b.z += rz; break; }
            float adv = Math.max(0f, t * len - SKIN) / len;
            b.x += rx * adv; b.y += ry * adv; b.z += rz * adv;
            float nx = best.nx, ny = best.ny, nz = best.nz;
            if (walkableHit()) {
                if (nz > lastGroundNz) lastGroundNz = nz;
                lastGroundContact = true;
                b.groundNx = nx; b.groundNy = ny; b.groundNz = nz;
            } else if (nz < -0.3f) {
                lastCeilNz = Math.min(lastCeilNz, nz);
            } else if (!firstWall) {
                firstWall = true; firstWallNx = nx; firstWallNy = ny;
            }
            if (groundedMode && nz > 0f && nz < WALK_COS) {
                float hl = (float) Math.sqrt(nx * nx + ny * ny);
                if (hl > 1e-4f) { nx /= hl; ny /= hl; nz = 0f; }
                if (!firstWall) { firstWall = true; firstWallNx = nx; firstWallNy = ny; }
            }
            float remain = 1f - t;
            float qx = rx * remain, qy = ry * remain, qz = rz * remain;
            float into = qx * nx + qy * ny + qz * nz;
            if (into < 0) { qx -= nx * into; qy -= ny * into; qz -= nz * into; }
            if (havePrev) {
                float intoPrev = qx * px + qy * py + qz * pz;
                if (intoPrev < -1e-5f) {
                    // crease: slide along the line where both planes meet
                    float cxv = ny * pz - nz * py, cyv = nz * px - nx * pz, czv = nx * py - ny * px;
                    float cl = (float) Math.sqrt(cxv * cxv + cyv * cyv + czv * czv);
                    if (cl < 1e-5f) { qx = 0; qy = 0; qz = 0; }
                    else {
                        cxv /= cl; cyv /= cl; czv /= cl;
                        float d = qx * cxv + qy * cyv + qz * czv;
                        qx = cxv * d; qy = cyv * d; qz = czv * d;
                    }
                }
            }
            px = nx; py = ny; pz = nz; havePrev = true;
            rx = qx; ry = qy; rz = qz;
        }
        movedH = (float) Math.hypot(b.x - startX, b.y - startY);
    }

    /** Push the capsule out of any geometry it overlaps (spawn inside rock, moving props...). */
    public void depenetrate(CharacterBody b) {
        for (int pass = 0; pass < 4; pass++) {
            float pushX = 0, pushY = 0, pushZ = 0;
            boolean any = false;
            float minX = b.x - radius, maxX = b.x + radius, minY = b.y - radius, maxY = b.y + radius;
            float minZ = b.z, maxZ = b.z + height;
            for (int t = 0; t < soup.count; t++) {
                int q = t * 6;
                if (soup.b[q] > maxX || soup.b[q + 3] < minX || soup.b[q + 1] > maxY || soup.b[q + 4] < minY
                    || soup.b[q + 2] > maxZ || soup.b[q + 5] < minZ) continue;
                for (int i = 0; i < offsets.length; i++) {
                    double cz = b.z + offsets[i];
                    double d2 = SphereSweep.closestPoint(b.x, b.y, cz, soup, t, cp);
                    if (d2 >= (radius - 0.002) * (radius - 0.002)) continue;
                    double d = Math.sqrt(d2);
                    double nx, ny, nz;
                    if (d < 1e-6) {
                        nx = soup.n[t * 3]; ny = soup.n[t * 3 + 1]; nz = soup.n[t * 3 + 2];
                    } else {
                        nx = (b.x - cp[0]) / d; ny = (b.y - cp[1]) / d; nz = (cz - cp[2]) / d;
                    }
                    double depth = radius - d;
                    if (Math.abs(nx * depth) > Math.abs(pushX)) pushX = (float) (nx * depth);
                    if (Math.abs(ny * depth) > Math.abs(pushY)) pushY = (float) (ny * depth);
                    if (Math.abs(nz * depth) > Math.abs(pushZ)) pushZ = (float) (nz * depth);
                    any = true;
                }
            }
            if (!any) return;
            b.x += pushX; b.y += pushY; b.z += pushZ;
        }
    }

    /** Deepest penetration of any capsule sphere into the soup (metres), for tests and debugging. */
    public float penetration(CharacterBody b) {
        double worst = 0;
        for (int t = 0; t < soup.count; t++) {
            for (int i = 0; i < offsets.length; i++) {
                double d = Math.sqrt(SphereSweep.closestPoint(b.x, b.y, b.z + offsets[i], soup, t, cp));
                worst = Math.max(worst, radius - d);
            }
        }
        return (float) worst;
    }

    // ---------------------------------------------------------------- stepping

    /**
     * Advance one fixed step. wishVx/wishVy is the desired horizontal velocity (m/s). To jump,
     * set b.vz and b.grounded=false before calling. Updates grounded/blocked state.
     */
    public void step(CharacterBody b, float wishVx, float wishVy, float dt) {
        depenetrate(b);
        b.blocked = false;
        float dx = wishVx * dt, dy = wishVy * dt;
        if (b.grounded) {
            groundedStep(b, dx, dy);
        } else {
            airStep(b, dx, dy, dt);
        }
    }

    private void groundedStep(CharacterBody b, float dx, float dy) {
        float x0 = b.x, y0 = b.y, z0 = b.z;
        float want = (float) Math.hypot(dx, dy);
        slideMove(b, dx, dy, 0f, true);
        float m1 = movedH;
        if (firstWall) { b.blocked = true; b.wallNx = firstWallNx; b.wallNy = firstWallNy; }
        // Step-up only when a wall blocks a substantial part of the move head-on. Grazing
        // contact (sliding along a wall) or nearly-successful moves must not trigger it:
        // both caused every-frame reject spam and pops onto props the hero should walk past.
        float wl = (float) Math.hypot(firstWallNx, firstWallNy);
        float headOn = wl > 1e-4f && want > 1e-5f ? -(dx * firstWallNx + dy * firstWallNy) / (wl * want) : 0f;
        boolean obstructed = firstWall && headOn > 0.45f && m1 < want * 0.85f;
        if (want > 1e-5f && m1 < want - 0.002f && obstructed) {
            float x1 = b.x, y1 = b.y, z1 = b.z;
            boolean wasBlocked = b.blocked; float wnx = firstWallNx, wny = firstWallNy;
            b.x = x0; b.y = y0; b.z = z0;
            // raise as far as headroom allows, slide forward, drop back down
            float tUp = sweepAll(b.x, b.y, b.z, 0, 0, stepH);
            float rise = Math.max(0f, tUp * stepH - SKIN);
            boolean ok = false;
            float dbgM2 = -1, dbgTDown = -1, dbgNz = 99, dbgTriNz = 99, dbgDrop = 0;
            if (rise > 0.02f) {
                b.z += rise;
                slideMove(b, dx, dy, 0f, true);
                float m2 = movedH;
                dbgM2 = m2;
                if (m2 > m1 + 0.002f) {
                    float tDown = sweepAll(b.x, b.y, b.z, 0, 0, -(rise + 0.05f));
                    dbgTDown = tDown;
                    dbgNz = best.nz;
                    dbgTriNz = best.tri >= 0 ? soup.n[best.tri * 3 + 2] : 99;
                    boolean walkable = tDown < 1f && walkableHit();
                    if (tDown < 1f && !walkable) {
                        walkable = supportedAhead(b, dx, dy, tDown, rise + 0.05f);
                    }
                    if (tDown < 1f && walkable) {
                        b.z -= Math.max(0f, tDown * (rise + 0.05f) - SKIN);
                        dbgDrop = b.z - z0;
                        ok = b.z - z0 <= stepH + 0.01f;
                    }
                }
            }
            if (DEBUG && !ok) System.out.printf(java.util.Locale.ROOT,
                "[phys] step detail rise=%.3f m1=%.4f m2=%.4f tDown=%.2f hitNz=%.2f triNz=%.2f drop=%.2f%n",
                rise, m1, dbgM2, dbgTDown, dbgNz, dbgTriNz, dbgDrop);
            if (ok) {
                b.blocked = false;
                if (DEBUG) System.out.printf(java.util.Locale.ROOT,
                    "[phys] step-up +%.2f at (%.2f,%.2f,%.2f)%n", b.z - z0, b.x, b.y, b.z);
            } else {
                b.x = x1; b.y = y1; b.z = z1; b.blocked = wasBlocked; b.wallNx = wnx; b.wallNy = wny;
                if (DEBUG) System.out.printf(java.util.Locale.ROOT,
                    "[phys] step-up rejected at (%.2f,%.2f,%.2f)%n", x0, y0, z0);
            }
        }
        // snap to the ground below (stairs/slopes downhill), else start falling
        float snap = stepH + 0.1f;
        float t = sweepAll(b.x, b.y, b.z, 0, 0, -snap);
        boolean snapWalkable = t < 1f && walkableHit();
        if (t < 1f && !snapWalkable && want > 1e-5f) {
            snapWalkable = supportedAhead(b, dx, dy, t, snap);
        }
        if (t < 1f && snapWalkable) {
            b.z -= Math.max(0f, t * snap - SKIN);
            b.groundNx = best.nx; b.groundNy = best.ny; b.groundNz = best.nz;
            b.grounded = true;
            b.vz = 0;
        } else {
            b.grounded = false;
            b.vz = 0;
        }
    }

    /**
     * Bevel-aware support test: the direct contact is steep, but a walkable surface may
     * exist a few cm ahead in the move direction (stair risers in the cooked meshes are
     * ~75 deg bevels ~10cm wide with flat treads beyond). Returns true when a probe 0.25m
     * ahead finds walkable ground within 0.2m height of the direct contact.
     */
    private boolean supportedAhead(CharacterBody b, float dx, float dy, float tDirect, float dropDist) {
        float fl = (float) Math.hypot(dx, dy);
        if (fl < 1e-5f) return false;
        float fx = dx / fl, fy = dy / fl;
        // The capsule footprint (0.7m diameter) bridges small non-walkable features like the
        // ~10cm bevelled riser edges of worn stone stairs. While moving, support is judged by
        // the surface ahead inside the footprint: if it is walkable the capsule can cross.
        // Steep mountain slopes fail this probe too, cliff lips find nothing - both reject.
        float t2 = sweepAll(b.x + fx * 0.25f, b.y + fy * 0.25f, b.z, 0, 0, -dropDist);
        if (t2 < 1f && walkableHit()) return true;
        if (DEBUG) System.out.printf(java.util.Locale.ROOT,
            "[phys] probeAhead fail t2=%.2f nz=%.2f%n", t2, best.nz);
        return false;
    }

    private void airStep(CharacterBody b, float dx, float dy, float dt) {
        b.vz = Math.max(-TERMINAL, b.vz - GRAVITY * dt);
        slideMove(b, dx, dy, b.vz * dt, false);
        if (firstWall) { b.blocked = true; b.wallNx = firstWallNx; b.wallNy = firstWallNy; }
        if (lastGroundContact && b.vz <= 0f) {
            b.grounded = true;
            b.vz = 0;
        } else if (lastCeilNz < -0.3f && b.vz > 0f) {
            b.vz = 0;
        }
    }

    // ---------------------------------------------------------------- swimming

    /**
     * Surface swimming: a critically damped spring holds the feet at targetZ (the buoyant
     * rest height), horizontal motion slides against solid geometry like on land. No diving.
     */
    public void swimStep(CharacterBody b, float wishVx, float wishVy, float dt, float targetZ) {
        depenetrate(b);
        b.blocked = false;
        b.grounded = false;
        float a = 36f * (targetZ - b.z) - 12f * b.vz;
        b.vz = Math.max(-6f, Math.min(6f, b.vz + a * dt));
        slideMove(b, wishVx * dt, wishVy * dt, b.vz * dt, false);
        if (firstWall) { b.blocked = true; b.wallNx = firstWallNx; b.wallNy = firstWallNy; }
    }

    // ---------------------------------------------------------------- vaulting

    private final float[] vaultOut = new float[3];

    /**
     * Look for a ledge directly ahead (direction fx,fy unit) that the capsule can mantle onto:
     * top surface walkable, between a step and ~1.2m above the feet, with room to stand.
     * Returns the target feet position {x,y,z} or null. Not allocation-free on success only.
     */
    public float[] findVault(CharacterBody b, float fx, float fy) {
        return findVault(b, fx, fy, 0f);
    }

    /** extraRise raises the reachable ledge height (e.g. climbing out of water from a deep float). */
    public float[] findVault(CharacterBody b, float fx, float fy, float extraRise) {
        final float reach = radius + 0.3f;
        final float maxRise = 1.25f + extraRise;
        float px = b.x + fx * reach, py = b.y + fy * reach;
        // drop a sphere from above the maximum ledge height down to the current feet height
        float startZ = b.z + maxRise + radius + 0.1f;
        best.reset();
        float travel = startZ - (b.z + stepH + radius - 0.05f);
        float bestT = 1f;
        for (int t = 0; t < soup.count; t++) {
            int q = t * 6;
            if (soup.b[q] > px + radius || soup.b[q + 3] < px - radius || soup.b[q + 1] > py + radius || soup.b[q + 4] < py - radius
                || soup.b[q + 2] > startZ || soup.b[q + 5] < b.z + stepH - 0.1f) continue;
            SphereSweep.sweep(px, py, startZ, 0, 0, -travel, radius, soup, t, best);
        }
        bestT = best.t;
        if (bestT >= 1f || !walkableHit()) return null;
        float topZ = startZ - bestT * travel - radius;
        if (topZ < b.z + stepH - 0.05f || topZ > b.z + maxRise) return null;
        CharacterBody probe = new CharacterBody();
        probe.set(px, py, topZ + 0.02f);
        if (penetration(probe) > 0.03f) return null;
        vaultOut[0] = px; vaultOut[1] = py; vaultOut[2] = topZ + 0.01f;
        return vaultOut;
    }
}
