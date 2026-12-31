package ca.artemis.engine.anim;

/**
 * A skeletal animation clip bound to a specific {@link Skeleton}: per-bone position and
 * rotation keyframe tracks plus pose fallback values.
 *
 * Semantics validated against Gothic 3 `.xmot` data: keyframes are ABSOLUTE parent-relative
 * local transforms (not deltas). If a bone has no track for a property, the pose fallback
 * value holds for the whole clip. Bones without a part keep their skeleton rest transform.
 * Interpolation is linear (nlerp for rotations) — the entire G3 corpus is linear-only.
 */
public class AnimationClip {

    public final float duration;
    public final int partCount;

    /** Skeleton bone index per part. */
    public final int[] boneIndex;
    /** Fallback pose positions, 3 floats per part. */
    public final float[] posePos;
    /** Fallback pose rotation quaternions, 4 floats per part. */
    public final float[] poseRot;
    /** Position track times per part, null when the property is constant. */
    public final float[][] posTimes;
    /** Position track values per part, packed 3 floats per key. */
    public final float[][] posValues;
    /** Rotation track times per part, null when the property is constant. */
    public final float[][] rotTimes;
    /** Rotation track values per part, packed 4 floats per key (x,y,z,w). */
    public final float[][] rotValues;

    /** Skeleton bone index → part index, -1 when the bone is not driven by this clip. */
    private final int[] boneToPart;

    public AnimationClip(float duration, int skeletonBoneCount, int[] boneIndex, float[] posePos, float[] poseRot,
            float[][] posTimes, float[][] posValues, float[][] rotTimes, float[][] rotValues) {
        this.duration = duration;
        this.partCount = boneIndex.length;
        this.boneIndex = boneIndex;
        this.posePos = posePos;
        this.poseRot = poseRot;
        this.posTimes = posTimes;
        this.posValues = posValues;
        this.rotTimes = rotTimes;
        this.rotValues = rotValues;
        this.boneToPart = new int[skeletonBoneCount];
        java.util.Arrays.fill(boneToPart, -1);
        for (int p = 0; p < partCount; p++) {
            boneToPart[boneIndex[p]] = p;
        }
    }

    public int partForBone(int bone) {
        return boneToPart[bone];
    }
}
