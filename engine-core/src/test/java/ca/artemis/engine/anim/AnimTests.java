package ca.artemis.engine.anim;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** JUnit-discovered regression suite for the anim package; every expectation is hand-computed. */
public class AnimTests {

    static int passed = 0, failed = 0;

    static void check(boolean cond, String name) {
        if (cond) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    static void near(float a, float b, float eps, String name) {
        if (Math.abs(a - b) > eps) {
            failed++;
            System.out.printf("FAIL: %s — expected %.5f got %.5f%n", name, b, a);
        } else {
            passed++;
        }
    }

    static final float SQ = (float) Math.sqrt(0.5); // sin/cos of 45°

    /**
     * Synthetic rig:
     *   root   pos(0,0,0) rot I
     *     spine  pos(0,10,0) rot I
     *       armHelper [HELPER] pos(5,0,0) rot Ry90
     *         arm pos(3,0,0) rot I
     * Collapsed: arm.parent = spine, arm local pos = (5,0,-3), rot = Ry90.
     * Ry90 right-handed about +Y maps x̂→-ẑ, i.e. (x,y,z)→(z,y,-x).
     */
    static Skeleton buildTestSkel() {
        String[] names = {"root", "spine", "armHelper", "arm"};
        String[] parents = {null, "root", "spine", "armHelper"};
        float[] pos = {
            0, 0, 0,
            0, 10, 0,
            5, 0, 0,
            3, 0, 0,
        };
        float[] rot = {
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, SQ, 0, SQ,   // Ry90
            0, 0, 0, 1,
        };
        return Skeleton.build(names, parents, pos, rot, i -> names[i].equals("armHelper"));
    }

    static int run() {
        passed = 0;
        failed = 0;
        Skeleton skel = buildTestSkel();

        // --- collapse structure ---
        check(skel.boneCount == 3, "helper collapsed away, 3 bones");
        int root = skel.boneIndex("root"), spine = skel.boneIndex("spine"), arm = skel.boneIndex("arm");
        check(root >= 0 && spine >= 0 && arm >= 0, "bone indices resolve");
        check(skel.boneIndex("armHelper") == -1, "helper not in skeleton");
        check(skel.parentIndex[root] == -1, "root has no parent");
        check(skel.parentIndex[spine] == root, "spine parent root");
        check(skel.parentIndex[arm] == spine, "arm parent spine after collapse");
        check(root < spine && spine < arm, "topological order");

        // --- collapsed local transform of arm ---
        // pos = helperPos + helperRot.rotate(armPos) = (5,0,0) + Ry90(3,0,0) = (5,0,0)+(0,0,-3) = (5,0,-3)
        near(skel.restPos[arm * 3], 5f, 1e-4f, "arm collapsed local pos x");
        near(skel.restPos[arm * 3 + 1], 0f, 1e-4f, "arm collapsed local pos y");
        near(skel.restPos[arm * 3 + 2], -3f, 1e-4f, "arm collapsed local pos z");
        // rot = Ry90 ⊗ I = Ry90
        near(skel.restRot[arm * 4 + 1], SQ, 1e-4f, "arm collapsed local rot qy");
        near(skel.restRot[arm * 4 + 3], SQ, 1e-4f, "arm collapsed local rot qw");

        // --- rest-pose world composition ---
        PoseSampler sampler = new PoseSampler(skel);
        sampler.evaluateRest();
        float[] wp = sampler.worldPositions();
        // spine world pos (0,10,0); arm world pos = spine + I.rotate(5,0,-3) = (5,10,-3)
        near(wp[spine * 3 + 1], 10f, 1e-4f, "spine world y");
        near(wp[arm * 3], 5f, 1e-4f, "arm world x");
        near(wp[arm * 3 + 1], 10f, 1e-4f, "arm world y");
        near(wp[arm * 3 + 2], -3f, 1e-4f, "arm world z");

        // --- inverse bind: arm invPos should be -Ry(-90)·(5,10,-3) = -(3,10,5) = (-3,-10,-5) ---
        int off = arm * 16;
        near(skel.inverseBind[off + 12], -3f, 1e-3f, "arm invBind tx");
        near(skel.inverseBind[off + 13], -10f, 1e-3f, "arm invBind ty");
        near(skel.inverseBind[off + 14], -5f, 1e-3f, "arm invBind tz");

        // --- rest palette = identity per bone ---
        float[] palette = new float[skel.boneCount * 16];
        sampler.writeSkinPalette(palette);
        boolean ident = true;
        float[] ident16 = ca.artemis.engine.maths.Matrix4f.identity();
        for (int b = 0; b < skel.boneCount; b++) {
            for (int k = 0; k < 16; k++) {
                if (Math.abs(palette[b * 16 + k] - ident16[k]) > 1e-4f) {
                    ident = false;
                }
            }
        }
        check(ident, "rest-pose skin palette is identity for all bones");

        // --- sampling: rotation track on arm, identity at t=0 → Ry90 at t=1; mid = Ry45 ---
        int[] boneIndex = {arm};
        float[] posePos = {5, 0, -3};          // fallback = rest local (irrelevant here, pos track present)
        float[] poseRot = {0, SQ, 0, SQ};
        float[][] posTimes = {null};
        float[][] posValues = {null};
        float[][] rotTimes = {{0f, 1f}};
        float[][] rotValues = {{0, 0, 0, 1, 0, SQ, 0, SQ}};
        AnimationClip clip = new AnimationClip(1f, skel.boneCount, boneIndex, posePos, poseRot, posTimes, posValues, rotTimes, rotValues);

        sampler.evaluate(clip, 0.5f);
        float[] wr = sampler.worldRotations();
        // expected: Ry45 = (0, sin22.5, 0, cos22.5)
        double sin22 = Math.sin(Math.toRadians(22.5)), cos22 = Math.cos(Math.toRadians(22.5));
        near(wr[arm * 4 + 1], (float) sin22, 1e-3f, "nlerp mid rotation qy");
        near(wr[arm * 4 + 3], (float) cos22, 1e-3f, "nlerp mid rotation qw");

        // no position track → fallback posePos used: arm local pos (5,0,-3) → world pos spine(0,10,0)+rotI·(5,0,-3)
        near(wp[arm * 3], 5f, 1e-4f, "pos fallback x at t=0.5");
        near(wp[arm * 3 + 2], -3f, 1e-4f, "pos fallback z at t=0.5");

        // clamping: t=2 → final key (Ry90)
        sampler.evaluate(clip, 2f);
        wr = sampler.worldRotations();
        near(wr[arm * 4 + 1], SQ, 1e-3f, "clamp after end qy");
        // clamping: t=-1 → first key (identity)
        sampler.evaluate(clip, -1f);
        wr = sampler.worldRotations();
        near(wr[arm * 4 + 3], 1f, 1e-3f, "clamp before start qw=1");

        // bone absent from clip keeps rest: spine has no part
        near(wr[spine * 4 + 3], 1f, 1e-4f, "undriven bone keeps rest rotation");

        // --- position track lerp ---
        float[][] posT2 = {{0f, 2f}};
        float[][] posV2 = {{0, 0, 0, 10, 0, 0}};
        AnimationClip clip2 = new AnimationClip(2f, skel.boneCount, boneIndex, posePos, poseRot, posT2, posV2, rotTimes, rotValues);
        sampler.evaluate(clip2, 1f);
        wp = sampler.worldPositions();
        // mid pos (5,0,0) local; spine rot identity → world x = 0+5
        near(wp[arm * 3], 5f, 1e-4f, "pos lerp midpoint world x");
        near(wp[arm * 3 + 1], 10f, 1e-4f, "pos lerp midpoint world y");

        // --- quaternion track values used directly as absolute locals ---
        // at t=1 exactly: rotation Ry90 → arm world rot = Ry90 (parent spine identity)
        sampler.evaluate(clip, 1f);
        wr = sampler.worldRotations();
        near(wr[arm * 4 + 1], SQ, 1e-3f, "absolute key at exactly t=1");

        // --- nlerp short-path: keys with opposite sign but same rotation must not flip ---
        float[][] rotT3 = {{0f, 1f}};
        // same rotation Ry90 encoded positively and negatively — interpolation must stay Ry90, not collapse to zero
        float[][] rotV3 = {{0, SQ, 0, SQ, 0, -SQ, 0, -SQ}};
        AnimationClip clip3 = new AnimationClip(1f, skel.boneCount, boneIndex, posePos, poseRot, posTimes, posValues, rotT3, rotV3);
        sampler.evaluate(clip3, 0.5f);
        wr = sampler.worldRotations();
        near(Math.abs(wr[arm * 4 + 1]), SQ, 1e-3f, "short-path: no degenerate interpolation");

        // --- mul4x4 correctness vs known product ---
        // A = translation(1,2,3), B = translation(10,20,30) → product translation(11,22,33)
        float[] tA = ca.artemis.engine.maths.Matrix4f.identity();
        tA[12] = 1; tA[13] = 2; tA[14] = 3;
        float[] tB = ca.artemis.engine.maths.Matrix4f.identity();
        tB[12] = 10; tB[13] = 20; tB[14] = 30;
        float[] prod = new float[16];
        PoseSampler.mul4x4(tA, 0, tB, 0, prod, 0);
        near(prod[12], 11f, 1e-5f, "mul4x4 translation x");
        near(prod[13], 22f, 1e-5f, "mul4x4 translation y");
        near(prod[14], 33f, 1e-5f, "mul4x4 translation z");

        System.out.printf("%n%d passed, %d failed%n", passed, failed);
        return failed;
    }

    @Test
    void animationRegressionSuite() {
        assertEquals(0, run());
    }
}
