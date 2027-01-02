package ca.artemis.game.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** JUnit regression suite for world draw pipeline selection. */
public class WorldRendererTests {
    private static int failed, passed;

    private static void check(String name, boolean ok, String detail) {
        if (ok) passed++; else failed++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  " + detail));
    }

    static int run() {
        passed = 0;
        failed = 0;
        MeshSet solidSet = new MeshSet();
        Material solid = new Material();
        solid.maskRef = 0.5f; // static alpha-tested cards still use the one-sided architecture pipeline
        check("solid static ranges are back-face-culled", !WorldRenderer.twoSidedRange(solidSet, solid, 0), "classified two-sided");

        Material leaf = new Material();
        leaf.graphMode = 16;
        check("leaf materials remain two-sided", WorldRenderer.twoSidedRange(solidSet, leaf, 0), "classified culled");
        leaf.graphMode = 64;
        check("exact tree leaf materials remain two-sided", WorldRenderer.twoSidedRange(solidSet, leaf, 0), "classified culled");
        leaf.graphMode = 128;
        check("legacy tree leaf materials remain two-sided", WorldRenderer.twoSidedRange(solidSet, leaf, 0), "classified culled");

        MeshSet grassSet = new MeshSet();
        grassSet.paintedVegetation = true;
        check("painted vegetation remains two-sided", WorldRenderer.twoSidedRange(grassSet, solid, 0), "classified culled");

        MeshSet treeSet = new MeshSet();
        treeSet.treeLevels = new GpuMesh[] {new GpuMesh(), new GpuMesh()};
        treeSet.treeMeshCount = 1;
        check("tree mesh geometry follows material culling", !WorldRenderer.twoSidedRange(treeSet, solid, 0), "classified two-sided");
        check("tree impostor cards remain two-sided", WorldRenderer.twoSidedRange(treeSet, solid, 1), "classified culled");

        MeshSet impostorSet = new MeshSet();
        impostorSet.lod2 = new GpuMesh();
        check("solid mesh lod0 is back-face-culled", !WorldRenderer.twoSidedRange(impostorSet, solid, 0), "classified two-sided");
        check("octahedral impostor cards remain two-sided", WorldRenderer.twoSidedRange(impostorSet, solid, 2), "classified culled");

        System.out.println("WorldRendererTests: " + passed + " passed, " + failed + " failed");
        return failed;
    }

    @Test
    void worldRendererRegressionSuite() {
        assertEquals(0, run());
    }
}
