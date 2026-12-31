package ca.artemis.engine.anim;

import java.util.HashMap;
import java.util.function.IntPredicate;

import ca.artemis.engine.maths.Quaternion;
import ca.artemis.engine.maths.Vector3f;

/**
 * Skeleton: a flat, topologically-ordered bone hierarchy with parent-relative rest
 * transforms and inverse-bind matrices. Format-independent — the cooker/loader builds
 * it from whatever source format applies.
 *
 * Semantics validated against Gothic 3 `.xact` data (see docs/animation_spike_plan.md):
 * rigs may contain helper joints that animations never target; {@link #build} collapses
 * them, composing their transforms into their children, so the resulting hierarchy is
 * exactly the one animation clips address.
 *
 * Scale is not yet supported: rest scales are ignored (Gothic 3 corpus: shear never used,
 * non-identity scale on only 20 of 38,936 nodes). Rotation composition is exact TR algebra.
 */
public class Skeleton {

    public final int boneCount;
    /** Bone names, topologically sorted (parents always precede children). */
    public final String[] boneNames;
    /** Parent bone index per bone, -1 for roots. Indices into the collapsed hierarchy. */
    public final int[] parentIndex;
    /** Rest pose positions, 3 floats per bone, relative to the (collapsed) parent. */
    public final float[] restPos;
    /** Rest pose rotation quaternions (x,y,z,w), 4 floats per bone. */
    public final float[] restRot;
    /** Inverse-bind matrices, column-major, 16 floats per bone. */
    public final float[] inverseBind;

    private final HashMap<String, Integer> indexByName;

    private Skeleton(String[] boneNames, int[] parentIndex, float[] restPos, float[] restRot, float[] inverseBind) {
        this.boneCount = boneNames.length;
        this.boneNames = boneNames;
        this.parentIndex = parentIndex;
        this.restPos = restPos;
        this.restRot = restRot;
        this.inverseBind = inverseBind;
        this.indexByName = new HashMap<>();
        for (int i = 0; i < boneCount; i++) {
            indexByName.put(boneNames[i], i);
        }
    }

    public int boneIndex(String name) {
        Integer idx = indexByName.get(name);
        return idx == null ? -1 : idx;
    }

    /**
     * Direct construction from flat arrays (already collapsed, inverse binds computed) —
     * the cooked-format path. Arrays are used defensively-copied. Caller must guarantee
     * topological order (parents precede children).
     */
    public static Skeleton fromFlatArrays(String[] boneNames, int[] parentIndex, float[] restPos, float[] restRot,
            float[] inverseBind) {
        return new Skeleton(
            boneNames.clone(), parentIndex.clone(), restPos.clone(), restRot.clone(), inverseBind.clone());
    }

    /**
     * Build a skeleton from a raw hierarchy, collapsing helper nodes.
     *
     * @param names        node names (any order)
     * @param parentNames  parent node name per node (null or empty for roots)
     * @param positions    parent-relative rest positions, 3 floats per node
     * @param rotations    parent-relative rest rotation quaternions, 4 floats per node
     * @param isHelper     predicate: true for helper joints to collapse away.
     *                     Their transforms compose into their nearest kept descendants.
     */
    public static Skeleton build(String[] names, String[] parentNames, float[] positions, float[] rotations,
            IntPredicate isHelper) {
        int n = names.length;
        HashMap<String, Integer> rawIndex = new HashMap<>();
        for (int i = 0; i < n; i++) {
            rawIndex.put(names[i], i);
        }
        int[] parentOf = new int[n];
        for (int i = 0; i < n; i++) {
            String p = parentNames[i];
            Integer pi = p == null || p.isEmpty() ? null : rawIndex.get(p);
            parentOf[i] = pi == null ? -1 : pi;
        }

        // collapse: for each kept node, compose chain transforms up through helper ancestors
        // TR composition: (p,r) chain — parent-first accumulation
        int[] collapsedParentRaw = new int[n];
        float[] composedPos = new float[n * 3];
        float[] composedRot = new float[n * 4];
        Vector3f tmpV = new Vector3f();
        for (int i = 0; i < n; i++) {
            if (isHelper.test(i)) {
                continue;
            }
            // chain from node upward: acc = nodeLocal, then prepend helper ancestors one at a time
            float px = positions[i * 3], py = positions[i * 3 + 1], pz = positions[i * 3 + 2];
            float qx = rotations[i * 4], qy = rotations[i * 4 + 1], qz = rotations[i * 4 + 2], qw = rotations[i * 4 + 3];
            int par = parentOf[i];
            while (par >= 0 && isHelper.test(par)) {
                // parent transform (pp, rp) composed with current (p, r):
                // pos' = pp + rp.rotate(p); rot' = rp ⊗ r
                float ppx = positions[par * 3], ppy = positions[par * 3 + 1], ppz = positions[par * 3 + 2];
                Quaternion rp = new Quaternion(rotations[par * 4], rotations[par * 4 + 1], rotations[par * 4 + 2], rotations[par * 4 + 3]).normalize();
                tmpV.set(px, py, pz);
                rp.rotate(tmpV);
                px = ppx + tmpV.x; py = ppy + tmpV.y; pz = ppz + tmpV.z;
                Quaternion r = new Quaternion(qx, qy, qz, qw);
                rp.mul(r);
                qx = rp.x; qy = rp.y; qz = rp.z; qw = rp.w;
                par = parentOf[par];
            }
            collapsedParentRaw[i] = par;
            composedPos[i * 3] = px; composedPos[i * 3 + 1] = py; composedPos[i * 3 + 2] = pz;
            composedRot[i * 4] = qx; composedRot[i * 4 + 1] = qy; composedRot[i * 4 + 2] = qz; composedRot[i * 4 + 3] = qw;
        }

        // kept nodes in topological order
        int[] depth = new int[n];
        for (int i = 0; i < n; i++) {
            if (isHelper.test(i)) {
                continue;
            }
            int d = 0, j = i;
            while (collapsedParentRaw[j] >= 0) {
                j = collapsedParentRaw[j];
                d++;
            }
            depth[i] = d;
        }
        Integer[] order = new Integer[n];
        int keptCount = 0;
        for (int i = 0; i < n; i++) {
            if (!isHelper.test(i)) {
                order[keptCount++] = i;
            }
        }
        java.util.Arrays.sort(order, 0, keptCount, (a, b) -> depth[a] - depth[b]);

        // remap to flat arrays
        int[] rawToFlat = new int[n];
        java.util.Arrays.fill(rawToFlat, -1);
        String[] outNames = new String[keptCount];
        int[] outParent = new int[keptCount];
        float[] outPos = new float[keptCount * 3];
        float[] outRot = new float[keptCount * 4];
        for (int flat = 0; flat < keptCount; flat++) {
            int raw = order[flat];
            rawToFlat[raw] = flat;
        }
        for (int flat = 0; flat < keptCount; flat++) {
            int raw = order[flat];
            outNames[flat] = names[raw];
            int cp = collapsedParentRaw[raw];
            outParent[flat] = cp < 0 ? -1 : rawToFlat[cp];
            System.arraycopy(composedPos, raw * 3, outPos, flat * 3, 3);
            System.arraycopy(composedRot, raw * 4, outRot, flat * 4, 4);
        }

        // rest world transforms → inverse binds (rigid inverse: rotation conjugate, no scale)
        float[] invBind = new float[keptCount * 16];
        float[] worldPosX = new float[keptCount];
        float[] worldPosY = new float[keptCount];
        float[] worldPosZ = new float[keptCount];
        float[] worldRotX = new float[keptCount];
        float[] worldRotY = new float[keptCount];
        float[] worldRotZ = new float[keptCount];
        float[] worldRotW = new float[keptCount];
        Vector3f lv = new Vector3f();
        for (int flat = 0; flat < keptCount; flat++) {
            int par = outParent[flat];
            float lx = outPos[flat * 3], ly = outPos[flat * 3 + 1], lz = outPos[flat * 3 + 2];
            Quaternion lr = new Quaternion(outRot[flat * 4], outRot[flat * 4 + 1], outRot[flat * 4 + 2], outRot[flat * 4 + 3]).normalize();
            if (par < 0) {
                worldPosX[flat] = lx; worldPosY[flat] = ly; worldPosZ[flat] = lz;
                worldRotX[flat] = lr.x; worldRotY[flat] = lr.y; worldRotZ[flat] = lr.z; worldRotW[flat] = lr.w;
            } else {
                Quaternion pr = new Quaternion(worldRotX[par], worldRotY[par], worldRotZ[par], worldRotW[par]);
                lv.set(lx, ly, lz);
                pr.rotate(lv);
                worldPosX[flat] = worldPosX[par] + lv.x;
                worldPosY[flat] = worldPosY[par] + lv.y;
                worldPosZ[flat] = worldPosZ[par] + lv.z;
                pr.mul(lr);
                worldRotX[flat] = pr.x; worldRotY[flat] = pr.y; worldRotZ[flat] = pr.z; worldRotW[flat] = pr.w;
            }
        }
        Quaternion invQ = new Quaternion();
        for (int flat = 0; flat < keptCount; flat++) {
            invQ.set(worldRotX[flat], worldRotY[flat], worldRotZ[flat], worldRotW[flat]).conjugate();
            int off = flat * 16;
            invQ.writeRotationMatrix(invBind, off);
            // translation = -invRot * worldPos
            lv.set(worldPosX[flat], worldPosY[flat], worldPosZ[flat]);
            invQ.rotate(lv);
            invBind[off + 12] = -lv.x;
            invBind[off + 13] = -lv.y;
            invBind[off + 14] = -lv.z;
        }

        return new Skeleton(outNames, outParent, outPos, outRot, invBind);
    }
}
