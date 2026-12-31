package ca.artemis.game.world;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * CPU collision queries over the cooked static geometry: landscape cells plus solid
 * props (stones, rocks, architecture) — vegetation and small clutter excluded. Serves
 * both vertical height queries (what can I stand on) and horizontal blocking rays
 * (what wall am I walking into). Trees are excluded: trunks need dedicated handling.
 *
 * Both cooked files are memory-mapped and read lazily: startup cost is the header scan
 * only (~ms), vertex pages fault in on demand for whatever region the hero is in.
 * A vertical ray is cast in mesh-local space (inverse instance transform) and the
 * highest hit below a step-up threshold wins.
 */
public class TerrainHeight implements ca.artemis.game.physics.CollisionWorld {

    private static final float STEP_UP = 0.55f;  // hits up to this far above current z count as ground
    private static final float RAY_DEPTH = 20f;  // how far below the query point the ray reaches

    // mesh directory entry: offsets into meshes.cmesh
    private static class Mesh {
        int vertexCount;
        int indexCount;
        long vertexOffset; // byte offset of the 12-floats-per-vertex blob
        long indexOffset;  // byte offset of the int index blob
        float bcx, bcy, bcz, bradius; // mesh-local bounding sphere
        java.util.HashMap<Long, int[]> grid; // lazy xz triangle index
        int[] stamp;                         // gather de-duplication marks
        boolean water;                       // any material is a river/sea/ocean surface
    }

    private static class LandscapeInstance {
        int meshIndex;
        final float[] m = new float[16];   // local(cm,y-up) -> world(m,z-up)
        final float[] inv = new float[16]; // inverse
        float cx, cy, radius;              // world horizontal broadphase
    }

    private final MappedByteBuffer meshes;
    private final List<LandscapeInstance> instances = new ArrayList<>();
    private final java.util.HashMap<Long, List<LandscapeInstance>> instanceGrid = new java.util.HashMap<>();
    private static final float INST_CELL = 128f; // matches the max landscape tile radius
    private static final java.util.regex.Pattern WATER_MATERIAL =
        java.util.regex.Pattern.compile("(?i).*_water_(river|sea|ocean|lake|pond)_.*");
    private final java.util.List<LandscapeInstance> waterInstances = new ArrayList<>();
    private final Mesh[] meshDir;
    private static final ca.artemis.game.physics.CollisionFilter FILTER =
        new ca.artemis.game.physics.CollisionFilter(Path.of("/var/home/maxime/Data/Gothic3_Remake/assets/cooked/collision_overrides.tsv"));
    private final java.util.Map<String, Integer> solidFamilies = new java.util.TreeMap<>();

    public TerrainHeight(Path cookedDir) throws IOException {
        // ---- meshes.cmesh: scan headers, record blob offsets ----
        FileChannel meshChannel = new RandomAccessFile(cookedDir.resolve("meshes.cmesh").toFile(), "r").getChannel();
        meshes = meshChannel.map(FileChannel.MapMode.READ_ONLY, 0, meshChannel.size());
        meshes.order(ByteOrder.LITTLE_ENDIAN);
        int magic = meshes.getInt(0);
        if (magic != 0x434D4D33) throw new IOException("meshes.cmesh magic mismatch: " + Integer.toHexString(magic));
        int meshCount = meshes.getInt(4);
        meshDir = new Mesh[meshCount];
        long pos = 8;
        for (int i = 0; i < meshCount; i++) {
            int slen = meshes.getInt((int) pos); pos += 4 + slen;
            Mesh mesh = new Mesh();
            mesh.vertexCount = meshes.getInt((int) pos);
            mesh.indexCount = meshes.getInt((int) pos + 4);
            mesh.bcx = meshes.getFloat((int) pos + 8);
            mesh.bcy = meshes.getFloat((int) pos + 12);
            mesh.bcz = meshes.getFloat((int) pos + 16);
            mesh.bradius = meshes.getFloat((int) pos + 20);
            pos += 8 + 16; // counts + bounds sphere
            int ranges = meshes.getInt((int) pos); pos += 4;
            for (int r = 0; r < ranges; r++) {
                int mlen = meshes.getInt((int) pos);
                byte[] mb = new byte[mlen];
                for (int k = 0; k < mlen; k++) mb[k] = meshes.get((int) pos + 4 + k);
                if (WATER_MATERIAL.matcher(new String(mb)).matches()) mesh.water = true;
                pos += 4 + mlen + 8;
            }
            mesh.vertexOffset = pos;
            pos += (long) mesh.vertexCount * 48;
            mesh.indexOffset = pos;
            pos += (long) mesh.indexCount * 4 + (long) mesh.vertexCount * 16; // indices + tangents
            meshDir[i] = mesh;
        }

        // ---- instances.cinst: keep only landscape-cell instances ----
        FileChannel instChannel = new RandomAccessFile(cookedDir.resolve("instances.cinst").toFile(), "r").getChannel();
        MappedByteBuffer inst = instChannel.map(FileChannel.MapMode.READ_ONLY, 0, instChannel.size());
        inst.order(ByteOrder.LITTLE_ENDIAN);
        if (inst.getInt(0) != 0x43494E35) throw new IOException("instances.cinst magic mismatch");
        int meshsets = inst.getInt(4);
        long ip = 8;
        int kept = 0;
        for (int i = 0; i < meshsets; i++) {
            int slen = inst.getInt((int) ip); ip += 4;
            byte[] nameBytes = new byte[slen];
            for (int k = 0; k < slen; k++) nameBytes[k] = inst.get((int) ip + k);
            String stem = new String(nameBytes);
            ip += slen;
            int lod0 = inst.getInt((int) ip);
            int shadow = inst.getInt((int) ip + 12);
            ip += 16; // lod0..shadow
            int ninst = inst.getInt((int) ip); ip += 4;
            int ncells = inst.getInt((int) ip); ip += 4;
            ip += (long) ncells * 32;
            boolean isWaterSet = lod0 >= 0 && meshDir[lod0].water;
            if (isWaterSet) {
                for (int n = 0; n < ninst; n++) {
                    LandscapeInstance li = new LandscapeInstance();
                    li.meshIndex = lod0;
                    for (int k = 0; k < 16; k++) li.m[k] = inst.getFloat((int) ip + n * 64 + k * 4);
                    invertAffine(li.m, li.inv);
                    Mesh mesh = meshDir[lod0];
                    li.cx = li.m[0] * mesh.bcx + li.m[4] * mesh.bcy + li.m[8] * mesh.bcz + li.m[12];
                    li.cy = li.m[1] * mesh.bcx + li.m[5] * mesh.bcy + li.m[9] * mesh.bcz + li.m[13];
                    float sx = li.m[0] * li.m[0] + li.m[1] * li.m[1] + li.m[2] * li.m[2];
                    li.radius = mesh.bradius * (float) Math.sqrt(sx);
                    waterInstances.add(li);
                }
            }
            boolean stemCounted = false;
            for (int n = 0; n < ninst; n++) {
                boolean solid = false;
                if (!isWaterSet && lod0 >= 0) {
                    // instance scale (max column length) converts the cm bounding radius to meters
                    float m0 = inst.getFloat((int) ip), m1 = inst.getFloat((int) ip + 4), m2 = inst.getFloat((int) ip + 8);
                    float m4 = inst.getFloat((int) ip + 16), m5 = inst.getFloat((int) ip + 20), m6 = inst.getFloat((int) ip + 24);
                    float m8 = inst.getFloat((int) ip + 32), m9 = inst.getFloat((int) ip + 36), m10 = inst.getFloat((int) ip + 40);
                    float sx = m0 * m0 + m1 * m1 + m2 * m2;
                    float sy = m4 * m4 + m5 * m5 + m6 * m6;
                    float sz = m8 * m8 + m9 * m9 + m10 * m10;
                    float scale = (float) Math.sqrt(Math.max(sx, Math.max(sy, sz)));
                    float diameterM = meshDir[lod0].bradius * 2f * scale;
                    solid = FILTER.isCollision(stem, diameterM);
                    if (solid && !stemCounted) {
                        solidFamilies.merge(stem.replaceAll("_?\\d+[A-Za-z]?$", ""), ninst, Integer::sum);
                        stemCounted = true;
                    }
                }
                if (solid) {
                    LandscapeInstance li = new LandscapeInstance();
                    li.meshIndex = lod0;
                    for (int k = 0; k < 16; k++) li.m[k] = inst.getFloat((int) ip + k * 4);
                    invertAffine(li.m, li.inv);
                    // broadphase: transform the mesh-local bounding sphere into world space.
                    // (landscape instances sit at identity translation: vertices are world-cm,
                    // so the mesh bounds carry the actual location)
                    Mesh mesh = meshDir[lod0];
                    li.cx = li.m[0] * mesh.bcx + li.m[4] * mesh.bcy + li.m[8] * mesh.bcz + li.m[12];
                    li.cy = li.m[1] * mesh.bcx + li.m[5] * mesh.bcy + li.m[9] * mesh.bcz + li.m[13];
                    float sx = li.m[0] * li.m[0] + li.m[1] * li.m[1] + li.m[2] * li.m[2];
                    li.radius = mesh.bradius * (float) Math.sqrt(sx);
                    instances.add(li);
                    kept++;
                }
                ip += 64;
            }
        }
        for (LandscapeInstance li : instances) {
            long key = instKey(li.cx, li.cy);
            instanceGrid.computeIfAbsent(key, k -> new ArrayList<>()).add(li);
        }
        System.out.println("[terrain] collision service: " + kept + " solid instances, " + meshCount + " mesh headers");
        if (Boolean.getBoolean("artemis.terrainDebug")) {
            solidFamilies.entrySet().stream().sorted((a, b) -> b.getValue() - a.getValue()).limit(25)
                .forEach(en -> System.out.println("[terrain]   " + en.getValue() + "  " + en.getKey()));
        }
    }


    /**
     * Collect every solid triangle overlapping the world-space box into the soup (world space,
     * metres). The box is mapped into each instance's local xz grid, so cost scales with the
     * local triangle count, not the world size.
     */
    @Override
    public void gather(float minX, float minY, float minZ, float maxX, float maxY, float maxZ,
            ca.artemis.game.physics.TriangleSoup out) {
        out.clear();
        out.setRegion(minX, minY, minZ, maxX, maxY, maxZ);
        int c0x = (int) Math.floor(minX / INST_CELL) - 1, c1x = (int) Math.floor(maxX / INST_CELL) + 1;
        int c0y = (int) Math.floor(minY / INST_CELL) - 1, c1y = (int) Math.floor(maxY / INST_CELL) + 1;
        float[] corner = new float[3];
        for (int cx = c0x; cx <= c1x; cx++) {
            for (int cy = c0y; cy <= c1y; cy++) {
                List<LandscapeInstance> cell = instanceGrid.get((long) cx << 32 | (cy & 0xffffffffL));
                if (cell == null) continue;
                for (LandscapeInstance li : cell) {
                    float ex = Math.max(Math.max(minX - li.cx, li.cx - maxX), 0f);
                    float ey = Math.max(Math.max(minY - li.cy, li.cy - maxY), 0f);
                    if (ex * ex + ey * ey > li.radius * li.radius) continue;
                    // box corners -> local space (inverse linear part after removing translation)
                    float lminX = Float.MAX_VALUE, lmaxX = -Float.MAX_VALUE, lminZ = Float.MAX_VALUE, lmaxZ = -Float.MAX_VALUE;
                    for (int k = 0; k < 8; k++) {
                        float wx = (k & 1) == 0 ? minX : maxX, wy = (k & 2) == 0 ? minY : maxY, wz = (k & 4) == 0 ? minZ : maxZ;
                        float ox = wx - li.m[12], oy = wy - li.m[13], oz = wz - li.m[14];
                        float lx = li.inv[0] * ox + li.inv[4] * oy + li.inv[8] * oz;
                        float lz = li.inv[2] * ox + li.inv[6] * oy + li.inv[10] * oz;
                        lminX = Math.min(lminX, lx); lmaxX = Math.max(lmaxX, lx);
                        lminZ = Math.min(lminZ, lz); lmaxZ = Math.max(lmaxZ, lz);
                    }
                    Mesh mesh = meshDir[li.meshIndex];
                    if (mesh.grid == null) buildGrid(mesh);
                    if (mesh.stamp == null) mesh.stamp = new int[mesh.indexCount / 3];
                    int stamp = ++gatherStamp;
                    int gx0 = (int) Math.floor(lminX / GRID_CM), gx1 = (int) Math.floor(lmaxX / GRID_CM);
                    int gz0 = (int) Math.floor(lminZ / GRID_CM), gz1 = (int) Math.floor(lmaxZ / GRID_CM);
                    for (int gx = gx0; gx <= gx1; gx++) {
                        for (int gz = gz0; gz <= gz1; gz++) {
                            int[] tris = mesh.grid.get((long) gx << 32 | (gz & 0xffffffffL));
                            if (tris == null) continue;
                            for (int t : tris) {
                                if (mesh.stamp[t] == stamp) continue;
                                mesh.stamp[t] = stamp;
                                addWorldTriangle(mesh, li, t, minX, minY, minZ, maxX, maxY, maxZ, out);
                            }
                        }
                    }
                }
            }
        }
    }

    private int gatherStamp;
    private final float[] tv = new float[9];

    private void addWorldTriangle(Mesh mesh, LandscapeInstance li, int t, float minX, float minY, float minZ,
            float maxX, float maxY, float maxZ, ca.artemis.game.physics.TriangleSoup out) {
        for (int k = 0; k < 3; k++) {
            int vi = meshes.getInt((int) (mesh.indexOffset + t * 12L + k * 4));
            long vo = mesh.vertexOffset + vi * 48L;
            float x = meshes.getFloat((int) vo), y = meshes.getFloat((int) vo + 4), z = meshes.getFloat((int) vo + 8);
            tv[k * 3] = li.m[0] * x + li.m[4] * y + li.m[8] * z + li.m[12];
            tv[k * 3 + 1] = li.m[1] * x + li.m[5] * y + li.m[9] * z + li.m[13];
            tv[k * 3 + 2] = li.m[2] * x + li.m[6] * y + li.m[10] * z + li.m[14];
        }
        float tminX = Math.min(tv[0], Math.min(tv[3], tv[6])), tmaxX = Math.max(tv[0], Math.max(tv[3], tv[6]));
        float tminY = Math.min(tv[1], Math.min(tv[4], tv[7])), tmaxY = Math.max(tv[1], Math.max(tv[4], tv[7]));
        float tminZ = Math.min(tv[2], Math.min(tv[5], tv[8])), tmaxZ = Math.max(tv[2], Math.max(tv[5], tv[8]));
        if (tmaxX < minX || tminX > maxX || tmaxY < minY || tminY > maxY || tmaxZ < minZ || tminZ > maxZ) return;
        out.add(tv[0], tv[1], tv[2], tv[3], tv[4], tv[5], tv[6], tv[7], tv[8]);
    }

    /**
     * Highest terrain z at (x,y) below zRef + STEP_UP, or Float.NaN if no terrain hit.
     * Cost: a few hundred ray-triangle tests typically (landscape median ~400 tris).
     */
    public float heightAt(float x, float y, float zRef) {
        return scan(x, y, zRef, RAY_DEPTH);
    }

    /**
     * Highest terrain z in the whole vertical column at (x,y), regardless of depth.
     * Spawn-snapping only; in-game queries should use heightAt (depth-constrained).
     */
    public float probeColumn(float x, float y) {
        return scan(x, y, 1e5f, 1e9f);
    }

    /**
     * Nearest blocking hit along a horizontal world-space ray, or Float.NaN.
     * normalOut (optional) receives the world-space surface normal. Instances are
     * rotation-aware: the ray transforms into mesh-local space like the height scan.
     */
    public float raycastHorizontal(float x, float y, float z, float dx, float dy, float maxDist, float[] normalOut) {
        float bestT = Float.NaN;
        float bestNx = 0, bestNy = 0, bestNz = 1;
        int cxi = (int) Math.floor(x / INST_CELL), cyi = (int) Math.floor(y / INST_CELL);
        float[] ln = new float[3];
        for (int cx = cxi - 1; cx <= cxi + 1; cx++) {
            for (int cy = cyi - 1; cy <= cyi + 1; cy++) {
                List<LandscapeInstance> cell = instanceGrid.get((long) cx << 32 | (cy & 0xffffffffL));
                if (cell == null) continue;
                for (LandscapeInstance li : cell) {
                    float ddx = x - li.cx, ddy = y - li.cy;
                    float reach = li.radius + maxDist + 0.5f;
                    if (ddx * ddx + ddy * ddy > reach * reach) continue;
                    // ray to local space
                    float ox = x - li.m[12], oy = y - li.m[13], oz = z - li.m[14];
                    float lx = li.inv[0] * ox + li.inv[4] * oy + li.inv[8] * oz;
                    float ly = li.inv[1] * ox + li.inv[5] * oy + li.inv[9] * oz;
                    float lz = li.inv[2] * ox + li.inv[6] * oy + li.inv[10] * oz;
                    float dxl = li.inv[0] * dx + li.inv[4] * dy;
                    float dyl = li.inv[1] * dx + li.inv[5] * dy;
                    float dzl = li.inv[2] * dx + li.inv[6] * dy;
                    float dl = (float) Math.sqrt(dxl * dxl + dyl * dyl + dzl * dzl);
                    if (dl < 1e-9f) continue;
                    dxl /= dl; dyl /= dl; dzl /= dl;
                    // local ray length for the world-space maxDist segment
                    float exl = li.inv[0] * dx * maxDist + li.inv[4] * dy * maxDist;
                    float eyl = li.inv[1] * dx * maxDist + li.inv[5] * dy * maxDist;
                    float ezl = li.inv[2] * dx * maxDist + li.inv[6] * dy * maxDist;
                    float maxT = exl * dxl + eyl * dyl + ezl * dzl;
                    float hitT = raycastMesh(li.meshIndex, lx, ly, lz, dxl, dyl, dzl, maxT, ln);
                    if (hitT >= 0) {
                        // world-space distance along the unit direction: scale local t back
                        // world distance: reconstruct the hit point and measure horizontally
                        float hx = lx + dxl * hitT, hy = ly + dyl * hitT, hz = lz + dzl * hitT;
                        float wx = li.m[0] * hx + li.m[4] * hy + li.m[8] * hz + li.m[12];
                        float wy = li.m[1] * hx + li.m[5] * hy + li.m[9] * hz + li.m[13];
                        float wd = (float) Math.hypot(wx - x, wy - y);
                        if (Float.isNaN(bestT) || wd < bestT) {
                            bestT = wd;
                            // normal local -> world via forward linear part, then renormalize
                            float wnx = li.m[0] * ln[0] + li.m[4] * ln[1] + li.m[8] * ln[2];
                            float wny = li.m[1] * ln[0] + li.m[5] * ln[1] + li.m[9] * ln[2];
                            float wnz = li.m[2] * ln[0] + li.m[6] * ln[1] + li.m[10] * ln[2];
                            float nl = (float) Math.sqrt(wnx * wnx + wny * wny + wnz * wnz);
                            if (nl > 1e-9f) { bestNx = wnx / nl; bestNy = wny / nl; bestNz = wnz / nl; }
                        }
                    }
                }
            }
        }
        if (!Float.isNaN(bestT) && normalOut != null) {
            normalOut[0] = bestNx; normalOut[1] = bestNy; normalOut[2] = bestNz;
        }
        return bestT;
    }

    private static long instKey(float x, float y) {
        return ((long) Math.floor(x / INST_CELL) << 32) | ((long) Math.floor(y / INST_CELL) & 0xffffffffL);
    }

    private float scan(float x, float y, float zRef, float depth) {
        return scan(null, x, y, zRef, depth);
    }

    private float scan(List<LandscapeInstance> only, float x, float y, float zRef, float depth) {
        float best = Float.NaN;
        float zTop = zRef + STEP_UP;
        if (only != null) {
            for (LandscapeInstance li : only) best = scanInstance(li, x, y, zTop, depth, best);
            return best;
        }
        int cxi = (int) Math.floor(x / INST_CELL), cyi = (int) Math.floor(y / INST_CELL);
        for (int cx = cxi - 1; cx <= cxi + 1; cx++) {
            for (int cy = cyi - 1; cy <= cyi + 1; cy++) {
                List<LandscapeInstance> cell = instanceGrid.get((long) cx << 32 | (cy & 0xffffffffL));
                if (cell == null) continue;
                for (LandscapeInstance li : cell) best = scanInstance(li, x, y, zTop, depth, best);
            }
        }
        return best;
    }

    /** Vertical ray from (x,y,zTop) against one instance; returns the higher of 'best' and the hit z. */
    private float scanInstance(LandscapeInstance li, float x, float y, float zTop, float depth, float best) {
        float dx = x - li.cx, dy = y - li.cy;
        if (dx * dx + dy * dy > li.radius * li.radius) return best;
        // ray in world space: origin (x, y, zTop), direction (0,0,-1), mapped to local space
        float ox = x - li.m[12], oy = y - li.m[13], oz = zTop - li.m[14];
        float lx = li.inv[0] * ox + li.inv[4] * oy + li.inv[8] * oz;
        float ly = li.inv[1] * ox + li.inv[5] * oy + li.inv[9] * oz;
        float lz = li.inv[2] * ox + li.inv[6] * oy + li.inv[10] * oz;
        float dxl = -li.inv[8], dyl = -li.inv[9], dzl = -li.inv[10];
        float dl = (float) Math.sqrt(dxl * dxl + dyl * dyl + dzl * dzl);
        dxl /= dl; dyl /= dl; dzl /= dl;
        float maxT = (li.inv[8] * -depth) * dxl + (li.inv[9] * -depth) * dyl + (li.inv[10] * -depth) * dzl;
        float hitT = raycastMesh(li.meshIndex, lx, ly, lz, dxl, dyl, dzl, maxT, null);
        if (hitT < 0) return best;
        float hx = lx + dxl * hitT, hy = ly + dyl * hitT, hz = lz + dzl * hitT;
        float wz = li.m[2] * hx + li.m[6] * hy + li.m[10] * hz + li.m[14];
        if (wz <= zTop + 0.01f && wz >= zTop - depth && (Float.isNaN(best) || wz > best)) return wz;
        return best;
    }

    /**
     * Highest water surface z at (x,y) at or below zTop (river/sea/ocean meshes only), or NaN.
     */
    public int waterInstanceCount() { return waterInstances.size(); }

    /** Debug: world-space centre xy and radius of water instance i. */
    public float[] waterInstanceInfo(int i) {
        LandscapeInstance li = waterInstances.get(i);
        return new float[]{li.cx, li.cy, li.radius};
    }

    public float waterSurfaceAt(float x, float y, float zTop) {
        return scan(waterInstances, x, y, zTop - STEP_UP, 200f);
    }

    /**
     * Ray-triangle over one mesh, accelerated by a lazily-built uniform grid over mesh-local
     * (x,z) — the horizontal plane for landscape instances (their matrices are rotation-free
     * axis conversions, so the ray is vertical in local space). Returns ray parameter t of the
     * nearest hit, or -1.
     */
    private float raycastMesh(int meshIndex, float ox, float oy, float oz, float dx, float dy, float dz,
            float maxT, float[] normalOut) {
        Mesh mesh = meshDir[meshIndex];
        if (mesh.grid == null) buildGrid(mesh);
        // 2D DDA over the xz grid along the ray. Triangles are inserted in every cell
        // their bbox overlaps, so testing exactly the crossed cells is sufficient; a
        // y-parallel ray degenerates to its home column. Neighbor ring included for the
        // entry cell because a ray can clip a triangle that barely straddles the border.
        // Budget-capped: absurdly long rays (column probes) terminate sanely.
        float bestT = -1f;
        int gx = (int) Math.floor(ox / GRID_CM);
        int gz = (int) Math.floor(oz / GRID_CM);
        float invDx = Math.abs(dx) < 1e-12f ? Float.MAX_VALUE : 1f / dx;
        float invDz = Math.abs(dz) < 1e-12f ? Float.MAX_VALUE : 1f / dz;
        int stepX = dx > 0 ? 1 : -1, stepZ = dz > 0 ? 1 : -1;
        float tMaxX = dx == 0 ? Float.MAX_VALUE
            : ((dx > 0 ? (gx + 1) * GRID_CM : gx * GRID_CM) - ox) * invDx;
        float tMaxZ = dz == 0 ? Float.MAX_VALUE
            : ((dz > 0 ? (gz + 1) * GRID_CM : gz * GRID_CM) - oz) * invDz;
        float tDeltaX = dx == 0 ? Float.MAX_VALUE : Math.abs(GRID_CM * invDx);
        float tDeltaZ = dz == 0 ? Float.MAX_VALUE : Math.abs(GRID_CM * invDz);
        int cx = gx, cz = gz;
        for (int budget = 2048; budget-- > 0;) {
            for (int nx = cx - 1; nx <= cx + 1; nx++) {
                for (int nz = cz - 1; nz <= cz + 1; nz++) {
                    // only the entry cell gets the neighbor ring; further cells are tested exactly
                    if ((nx != cx || nz != cz) && (cx != gx || cz != gz)) continue;
                    int[] cell = mesh.grid.get((long) nx << 32 | (nz & 0xffffffffL));
                    if (cell == null) continue;
                    for (int t : cell) {
                        int i0 = meshes.getInt((int) (mesh.indexOffset + t * 12L));
                        int i1 = meshes.getInt((int) (mesh.indexOffset + t * 12L + 4));
                        int i2 = meshes.getInt((int) (mesh.indexOffset + t * 12L + 8));
                        float hit = rayTri(meshes, mesh.vertexOffset, i0, i1, i2, ox, oy, oz, dx, dy, dz);
                        if (hit >= 0 && hit <= maxT && (bestT < 0 || hit < bestT)) {
                            bestT = hit;
                            if (normalOut != null) triNormal(meshes, mesh.vertexOffset, i0, i1, i2, dx, dy, dz, normalOut);
                        }
                    }
                }
            }
            // advance to the next crossed cell; stop when past maxT or past a found hit
            float tNext = Math.min(tMaxX, tMaxZ);
            if (tNext > maxT || (bestT >= 0 && tNext > bestT)) break;
            if (tMaxX < tMaxZ) { tMaxX += tDeltaX; cx += stepX; }
            else { tMaxZ += tDeltaZ; cz += stepZ; }
        }
        return bestT;
    }

    /** Triangle normal (unit, flipped to oppose the ray direction) in mesh-local space. */
    private static void triNormal(ByteBuffer buf, long vertBase, int i0, int i1, int i2,
            float dx, float dy, float dz, float[] out) {
        float ax = buf.getFloat((int) (vertBase + i0 * 48L));
        float ay = buf.getFloat((int) (vertBase + i0 * 48L + 4));
        float az = buf.getFloat((int) (vertBase + i0 * 48L + 8));
        float e1x = buf.getFloat((int) (vertBase + i1 * 48L)) - ax;
        float e1y = buf.getFloat((int) (vertBase + i1 * 48L + 4)) - ay;
        float e1z = buf.getFloat((int) (vertBase + i1 * 48L + 8)) - az;
        float e2x = buf.getFloat((int) (vertBase + i2 * 48L)) - ax;
        float e2y = buf.getFloat((int) (vertBase + i2 * 48L + 4)) - ay;
        float e2z = buf.getFloat((int) (vertBase + i2 * 48L + 8)) - az;
        float nx = e1y * e2z - e1z * e2y, ny = e1z * e2x - e1x * e2z, nz = e1x * e2y - e1y * e2x;
        float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len < 1e-9f) { out[0] = 0; out[1] = 0; out[2] = 1; return; }
        nx /= len; ny /= len; nz /= len;
        if (nx * dx + ny * dy + nz * dz > 0) { nx = -nx; ny = -ny; nz = -nz; }
        out[0] = nx; out[1] = ny; out[2] = nz;
    }

    private static final float GRID_CM = 500f; // grid cell size in mesh-local units (cm)

    /** Insert every triangle into the grid cells its xz bounding box overlaps. */
    private void buildGrid(Mesh mesh) {
        mesh.grid = new java.util.HashMap<>();
        int tris = mesh.indexCount / 3;
        for (int t = 0; t < tris; t++) {
            int i0 = meshes.getInt((int) (mesh.indexOffset + t * 12L));
            int i1 = meshes.getInt((int) (mesh.indexOffset + t * 12L + 4));
            int i2 = meshes.getInt((int) (mesh.indexOffset + t * 12L + 8));
            float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
            float minZ = Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
            for (int vi : new int[]{i0, i1, i2}) {
                float x = meshes.getFloat((int) (mesh.vertexOffset + vi * 48L));
                float z = meshes.getFloat((int) (mesh.vertexOffset + vi * 48L + 8));
                minX = Math.min(minX, x); maxX = Math.max(maxX, x);
                minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
            }
            int x0 = (int) Math.floor(minX / GRID_CM), x1 = (int) Math.floor(maxX / GRID_CM);
            int z0 = (int) Math.floor(minZ / GRID_CM), z1 = (int) Math.floor(maxZ / GRID_CM);
            for (int cx = x0; cx <= x1; cx++) {
                for (int cz = z0; cz <= z1; cz++) {
                    long key = (long) cx << 32 | (cz & 0xffffffffL);
                    int[] cell = mesh.grid.get(key);
                    if (cell == null) {
                        mesh.grid.put(key, new int[]{t});
                    } else {
                        int[] grown = java.util.Arrays.copyOf(cell, cell.length + 1);
                        grown[cell.length] = t;
                        mesh.grid.put(key, grown);
                    }
                }
            }
        }
    }

    /** Moller-Trumbore, vertices are 12 floats (48 bytes) stride, position at floats 0..2. */
    private static float rayTri(ByteBuffer buf, long vertBase, int i0, int i1, int i2,
            float ox, float oy, float oz, float dx, float dy, float dz) {
        float ax = buf.getFloat((int) (vertBase + i0 * 48L));
        float ay = buf.getFloat((int) (vertBase + i0 * 48L + 4));
        float az = buf.getFloat((int) (vertBase + i0 * 48L + 8));
        float bx = buf.getFloat((int) (vertBase + i1 * 48L));
        float by = buf.getFloat((int) (vertBase + i1 * 48L + 4));
        float bz = buf.getFloat((int) (vertBase + i1 * 48L + 8));
        float cx = buf.getFloat((int) (vertBase + i2 * 48L));
        float cy = buf.getFloat((int) (vertBase + i2 * 48L + 4));
        float cz = buf.getFloat((int) (vertBase + i2 * 48L + 8));
        float e1x = bx - ax, e1y = by - ay, e1z = bz - az;
        float e2x = cx - ax, e2y = cy - ay, e2z = cz - az;
        float px = dy * e2z - dz * e2y, py = dz * e2x - dx * e2z, pz = dx * e2y - dy * e2x;
        float det = e1x * px + e1y * py + e1z * pz;
        if (Math.abs(det) < 1e-9f) return -1f;
        float inv = 1f / det;
        float tx = ox - ax, ty = oy - ay, tz = oz - az;
        float u = (tx * px + ty * py + tz * pz) * inv;
        if (u < -1e-4f || u > 1.0001f) return -1f;
        float qx = ty * e1z - tz * e1y, qy = tz * e1x - tx * e1z, qz = tx * e1y - ty * e1x;
        float v = (dx * qx + dy * qy + dz * qz) * inv;
        if (v < -1e-4f || u + v > 1.0001f) return -1f;
        float tt = (e2x * qx + e2y * qy + e2z * qz) * inv;
        return tt > 0 ? tt : -1f;
    }

    /** Inverse of an affine 4x4 in column-major layout (adjugate; translation column 12..14). */
    private static void invertAffine(float[] m, float[] out) {
        // invert the 3x3 linear part via adjugate / det
        float a = m[0], b = m[4], c = m[8];
        float d = m[1], e = m[5], f = m[9];
        float g = m[2], h = m[6], i = m[10];
        float A = e * i - f * h, B = -(d * i - f * g), C = d * h - e * g;
        float det = a * A + b * B + c * C;
        float inv = 1f / det;
        // rows of inverse = cofactors transposed
        out[0] = A * inv;
        out[4] = (-(b * i - c * h)) * inv;
        out[8] = (b * f - c * e) * inv;
        out[1] = B * inv;
        out[5] = (a * i - c * g) * inv;
        out[9] = (-(a * f - c * d)) * inv;
        out[2] = C * inv;
        out[6] = (-(a * h - b * g)) * inv;
        out[10] = (a * e - b * d) * inv;
        out[3] = out[7] = out[11] = 0;
        out[12] = out[13] = out[14] = 0;
        out[15] = 1;
        // note: translation is handled by the caller subtracting m[12..14] first,
        // so this inverse is the linear part only — sufficient for direction+offset math
    }
}
