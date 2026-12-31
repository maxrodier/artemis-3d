package ca.artemis.engine.anim;

import ca.artemis.engine.maths.Quaternion;
import ca.artemis.engine.maths.Vector3f;

/**
 * Evaluates a {@link Skeleton} pose from an {@link AnimationClip} at a time in seconds.
 * Zero-allocation hot path: all scratch and output buffers are preallocated or caller-owned.
 *
 * Evaluation is TR algebra (no matrix math): worldRot = parentRot ⊗ localRot,
 * worldPos = parentPos + parentRot.rotate(localPos). Matrices are written only at the
 * palette-generation step, one per bone.
 */
public class PoseSampler {

    private final Skeleton skeleton;
    private final float[] worldPos;   // 3 per bone
    private final float[] worldRot;   // 4 per bone
    private final float[] poseScratch; // 16 per bone, for palette generation
    private final float[] localPosA;  // 3 per bone, local-pose scratch
    private final float[] localRotA;  // 4 per bone
    private final float[] localPosB;
    private final float[] localRotB;
    private final Quaternion tmpQ = new Quaternion();
    private final Quaternion tmpQ2 = new Quaternion();
    private final Vector3f tmpV = new Vector3f();
    private final float[] keyScratch = new float[4];

    public PoseSampler(Skeleton skeleton) {
        this.skeleton = skeleton;
        this.worldPos = new float[skeleton.boneCount * 3];
        this.worldRot = new float[skeleton.boneCount * 4];
        this.poseScratch = new float[skeleton.boneCount * 16];
        this.localPosA = new float[skeleton.boneCount * 3];
        this.localRotA = new float[skeleton.boneCount * 4];
        this.localPosB = new float[skeleton.boneCount * 3];
        this.localRotB = new float[skeleton.boneCount * 4];
    }

    /** Evaluate the rest pose (no clip). */
    public void evaluateRest() {
        evaluate(null, 0f);
    }

    /**
     * Evaluate the pose at clip time in seconds. Null clip means rest pose.
     * Times outside the clip range clamp to the boundary keys; looping is the caller's concern.
     */
    public void evaluate(AnimationClip clip, float time) {
        sampleLocals(clip, time, localPosA, localRotA);
        composeHierarchy(localPosA, localRotA);
    }

    /**
     * Evaluate the crossfade between two clips: sample both at their own times, blend in
     * local space (lerp positions, nlerp rotations with short-path correction) at weightB,
     * then compose the hierarchy once. Either clip may be null (rest pose). weightB 0/1
     * short-circuit to the single-clip path.
     */
    public void evaluateBlend(AnimationClip clipA, float timeA, AnimationClip clipB, float timeB, float weightB) {
        if (weightB <= 0f) {
            evaluate(clipA, timeA);
            return;
        }
        if (weightB >= 1f) {
            evaluate(clipB, timeB);
            return;
        }
        sampleLocals(clipA, timeA, localPosA, localRotA);
        sampleLocals(clipB, timeB, localPosB, localRotB);
        float wa = 1f - weightB;
        for (int bone = 0; bone < skeleton.boneCount; bone++) {
            int p3 = bone * 3, p4 = bone * 4;
            localPosA[p3]     = wa * localPosA[p3]     + weightB * localPosB[p3];
            localPosA[p3 + 1] = wa * localPosA[p3 + 1] + weightB * localPosB[p3 + 1];
            localPosA[p3 + 2] = wa * localPosA[p3 + 2] + weightB * localPosB[p3 + 2];
            float ax = localRotA[p4], ay = localRotA[p4 + 1], az = localRotA[p4 + 2], aw = localRotA[p4 + 3];
            float bx = localRotB[p4], by = localRotB[p4 + 1], bz = localRotB[p4 + 2], bw = localRotB[p4 + 3];
            if (ax * bx + ay * by + az * bz + aw * bw < 0) {
                bx = -bx; by = -by; bz = -bz; bw = -bw;
            }
            float x = wa * ax + weightB * bx, y = wa * ay + weightB * by,
                  z = wa * az + weightB * bz, w = wa * aw + weightB * bw;
            float invLen = 1f / (float) Math.sqrt(x * x + y * y + z * z + w * w + 1e-12f);
            localRotA[p4] = x * invLen; localRotA[p4 + 1] = y * invLen;
            localRotA[p4 + 2] = z * invLen; localRotA[p4 + 3] = w * invLen;
        }
        composeHierarchy(localPosA, localRotA);
    }

    /** Sample per-bone local transforms (parent-relative) into outPos/outRot. Null clip means rest pose. */
    private void sampleLocals(AnimationClip clip, float time, float[] outPos, float[] outRot) {
        float[] restPos = skeleton.restPos;
        float[] restRot = skeleton.restRot;
        for (int bone = 0; bone < skeleton.boneCount; bone++) {
            int part = clip == null ? -1 : clip.partForBone(bone);
            int p3 = bone * 3, p4 = bone * 4;
            if (part >= 0) {
                if (clip.posTimes[part] != null) {
                    sampleVec3(clip.posTimes[part], clip.posValues[part], time, keyScratch);
                    outPos[p3] = keyScratch[0]; outPos[p3 + 1] = keyScratch[1]; outPos[p3 + 2] = keyScratch[2];
                } else {
                    outPos[p3] = clip.posePos[part * 3]; outPos[p3 + 1] = clip.posePos[part * 3 + 1]; outPos[p3 + 2] = clip.posePos[part * 3 + 2];
                }
                if (clip.rotTimes[part] != null) {
                    sampleQuat(clip.rotTimes[part], clip.rotValues[part], time, keyScratch);
                    outRot[p4] = keyScratch[0]; outRot[p4 + 1] = keyScratch[1]; outRot[p4 + 2] = keyScratch[2]; outRot[p4 + 3] = keyScratch[3];
                } else {
                    outRot[p4] = clip.poseRot[part * 4]; outRot[p4 + 1] = clip.poseRot[part * 4 + 1]; outRot[p4 + 2] = clip.poseRot[part * 4 + 2]; outRot[p4 + 3] = clip.poseRot[part * 4 + 3];
                }
            } else {
                outPos[p3] = restPos[p3]; outPos[p3 + 1] = restPos[p3 + 1]; outPos[p3 + 2] = restPos[p3 + 2];
                outRot[p4] = restRot[p4]; outRot[p4 + 1] = restRot[p4 + 1]; outRot[p4 + 2] = restRot[p4 + 2]; outRot[p4 + 3] = restRot[p4 + 3];
            }
        }
    }

    /** Compose parent-relative local transforms into worldPos/worldRot in TR algebra. */
    private void composeHierarchy(float[] lPos, float[] lRot) {
        int[] parentIndex = skeleton.parentIndex;
        for (int bone = 0; bone < skeleton.boneCount; bone++) {
            int p3 = bone * 3, p4 = bone * 4;
            float lx = lPos[p3], ly = lPos[p3 + 1], lz = lPos[p3 + 2];
            float qx = lRot[p4], qy = lRot[p4 + 1], qz = lRot[p4 + 2], qw = lRot[p4 + 3];
            int parent = parentIndex[bone];
            if (parent < 0) {
                worldPos[p3] = lx; worldPos[p3 + 1] = ly; worldPos[p3 + 2] = lz;
                tmpQ.set(qx, qy, qz, qw).normalize();
                worldRot[p4] = tmpQ.x; worldRot[p4 + 1] = tmpQ.y; worldRot[p4 + 2] = tmpQ.z; worldRot[p4 + 3] = tmpQ.w;
            } else {
                tmpQ.set(worldRot[parent * 4], worldRot[parent * 4 + 1], worldRot[parent * 4 + 2], worldRot[parent * 4 + 3]);
                tmpV.set(lx, ly, lz);
                tmpQ.rotate(tmpV);
                worldPos[p3] = worldPos[parent * 3] + tmpV.x;
                worldPos[p3 + 1] = worldPos[parent * 3 + 1] + tmpV.y;
                worldPos[p3 + 2] = worldPos[parent * 3 + 2] + tmpV.z;
                tmpQ2.set(qx, qy, qz, qw).normalize();
                tmpQ.mul(tmpQ2);
                worldRot[p4] = tmpQ.x; worldRot[p4 + 1] = tmpQ.y; worldRot[p4 + 2] = tmpQ.z; worldRot[p4 + 3] = tmpQ.w;
            }
        }
    }

    /**
     * Write world-space bone transform matrices (translation + rotation), 16 floats per bone,
     * into {@code out} (length at least boneCount * 16).
     */
    public void writePoseMatrices(float[] out) {
        for (int bone = 0; bone < skeleton.boneCount; bone++) {
            int off = bone * 16;
            tmpQ.set(worldRot[bone * 4], worldRot[bone * 4 + 1], worldRot[bone * 4 + 2], worldRot[bone * 4 + 3]);
            tmpQ.writeRotationMatrix(out, off);
            out[off + 12] = worldPos[bone * 3];
            out[off + 13] = worldPos[bone * 3 + 1];
            out[off + 14] = worldPos[bone * 3 + 2];
        }
    }

    /**
     * Write the skinning palette: per bone, worldTransform × inverseBind, 16 floats per bone.
     * This is what the vertex shader consumes.
     */
    public void writeSkinPalette(float[] out) {
        writePoseMatrices(poseScratch);
        for (int bone = 0; bone < skeleton.boneCount; bone++) {
            mul4x4(poseScratch, bone * 16, skeleton.inverseBind, bone * 16, out, bone * 16);
        }
    }

    /** World joint positions, 3 floats per bone. Valid after evaluate. Direct internal reference — do not mutate. */
    public float[] worldPositions() {
        return worldPos;
    }

    /** World joint rotation quaternions, 4 floats per bone. Valid after evaluate. Direct internal reference — do not mutate. */
    public float[] worldRotations() {
        return worldRot;
    }

    // ---- sampling internals ----

    /** Binary-search the key pair bracketing time and linearly interpolate a vec3 track into out[0..2]. Clamps at boundaries. */
    static void sampleVec3(float[] times, float[] values, float time, float[] out) {
        int span = spanLo(times, time);
        if (span < 0) {
            int k = -span - 1;
            out[0] = values[k * 3]; out[1] = values[k * 3 + 1]; out[2] = values[k * 3 + 2];
            return;
        }
        float f = fraction(times, span, span + 1, time);
        int a = span * 3, b = (span + 1) * 3;
        out[0] = values[a] + (values[b] - values[a]) * f;
        out[1] = values[a + 1] + (values[b + 1] - values[a + 1]) * f;
        out[2] = values[a + 2] + (values[b + 2] - values[a + 2]) * f;
    }

    /** Binary-search and nlerp a quaternion track into out[0..3]. Clamps at boundaries, short-path corrected. */
    static void sampleQuat(float[] times, float[] values, float time, float[] out) {
        int span = spanLo(times, time);
        if (span < 0) {
            int k = -span - 1;
            out[0] = values[k * 4]; out[1] = values[k * 4 + 1]; out[2] = values[k * 4 + 2]; out[3] = values[k * 4 + 3];
            return;
        }
        float f = fraction(times, span, span + 1, time);
        int a = span * 4, b = (span + 1) * 4;
        float ax = values[a], ay = values[a + 1], az = values[a + 2], aw = values[a + 3];
        float bx = values[b], by = values[b + 1], bz = values[b + 2], bw = values[b + 3];
        // short-path correction
        if (ax * bx + ay * by + az * bz + aw * bw < 0) {
            bx = -bx; by = -by; bz = -bz; bw = -bw;
        }
        float x = ax + (bx - ax) * f, y = ay + (by - ay) * f, z = az + (bz - az) * f, w = aw + (bw - aw) * f;
        float invLen = 1f / (float) Math.sqrt(x * x + y * y + z * z + w * w);
        out[0] = x * invLen; out[1] = y * invLen; out[2] = z * invLen; out[3] = w * invLen;
    }

    /** Index of the span's low key, or negative -(k)-1 meaning clamp to single key k. */
    private static int spanLo(float[] times, float time) {
        if (time <= times[0]) {
            return -1;
        }
        int last = times.length - 1;
        if (time >= times[last]) {
            return -(last) - 1;
        }
        int lo = 0, hi = last;
        while (hi - lo > 1) {
            int mid = (lo + hi) / 2;
            if (times[mid] <= time) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return lo;
    }

    private static float fraction(float[] times, int lo, int hi, float time) {
        float span = times[hi] - times[lo];
        return span > 1e-9f ? (time - times[lo]) / span : 0f;
    }

    /** Column-major 4x4 multiply: dest = a × b, all with explicit offsets. */
    static void mul4x4(float[] a, int aOff, float[] b, int bOff, float[] dest, int dOff) {
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                float sum = 0;
                for (int k = 0; k < 4; k++) {
                    sum += a[aOff + k * 4 + row] * b[bOff + col * 4 + k];
                }
                dest[dOff + col * 4 + row] = sum;
            }
        }
    }
}
