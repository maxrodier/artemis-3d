package ca.artemis.game.world;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import ca.artemis.game.assets.G3Vfs;

/** JUnit regression suite for the derived persistent world index. */
public class WorldIndexTests {
    private static int failed, passed;

    private static void check(String name, boolean ok, String detail) {
        if (ok) passed++; else failed++;
        System.out.println((ok ? "PASS " : "FAIL ") + name + (ok ? "" : "  " + detail));
    }

    private static double determinant3(float[] m) {
        return m[0] * (m[5] * m[10] - m[6] * m[9])
            - m[4] * (m[1] * m[10] - m[2] * m[9])
            + m[8] * (m[1] * m[6] - m[2] * m[5]);
    }

    static int run(Path game) throws Exception {
        failed = 0;
        passed = 0;
        Path data = Files.isDirectory(game.resolve("Data")) ? game.resolve("Data") : game;
        if (!Files.exists(data.resolve("Projects_compiled.pak"))) {
            System.out.println("SKIP: original Gothic 3 Data/Projects_compiled.pak not found");
            return 0;
        }

        try (G3Vfs vfs = G3Vfs.open(data, List.of(
                "Projects_compiled", "_compiledMesh", "_compiledMaterial", "_compiledImage", "Speedtrees"))) {
            WorldIndex index = WorldIndex.openOrBuild(vfs, data, false);
            check("cache outside repository", !index.cacheFile().toAbsolutePath().normalize()
                .startsWith(Path.of("").toAbsolutePath().normalize()), index.cacheFile().toString());
            check("render record count", index.renderCount() == 177986, "count " + index.renderCount());
            check("vegetation record count", index.vegetationCount() == 1059610, "count " + index.vegetationCount());
            check("light record count", index.lightCount() == 4985, "count " + index.lightCount());
            check("indexed node count", index.parsedNodes() == 2390, "nodes " + index.parsedNodes());

            WorldIndex.SectorLookup sectors = index.sectors();
            check("sector lookup render rows", sectors.renderRowCount() == 169234,
                "rows " + sectors.renderRowCount());
            check("sector lookup vegetation rows", sectors.vegetationRowCount() == index.vegetationCount(),
                sectors.vegetationRowCount() + " vs " + index.vegetationCount());
            check("sector lookup light rows", sectors.lightRowCount() == index.lightCount(),
                sectors.lightRowCount() + " vs " + index.lightCount());
            check("sector lookup frozen", sectors.frozen(), "not frozen");

            int cellX = Math.floorDiv(95000, 10000);
            int cellZ = Math.floorDiv(-15000, 10000);
            int[] vegetationRows = sectors.vegetationRows(cellX, cellZ);
            check("known sector vegetation populated", vegetationRows.length == 2277,
                "rows " + vegetationRows.length);
            if (vegetationRows.length > 0) {
                WorldIndex.VegetationCursor first = index.vegetationRecord(vegetationRows[0]);
                check("known sector vegetation source", first.sourceX == 95000 && first.sourceZ == -15000,
                    first.sourceX + "," + first.sourceZ);
                check("known sector vegetation position",
                    Math.abs(first.values[0] - 90426.91f) < 0.02f && Math.abs(first.values[2] + 19599.846f) < 0.02f,
                    first.values[0] + "," + first.values[2]);
                check("vegetation archetype is source xcmsh",
                    index.string(first.meshResourceId).endsWith(".xcmsh"), index.string(first.meshResourceId));
            }

            int[] renderRows = sectors.renderRows(cellX, cellZ);
            check("known sector render rows populated", renderRows.length == 809, "rows " + renderRows.length);
            if (renderRows.length > 0) {
                WorldIndex.RenderCursor first = index.renderRecord(renderRows[0]);
                float[] matrix = first.matrix12();
                boolean finite = true;
                for (float value : matrix) finite &= Float.isFinite(value);
                check("random-access render matrix finite", finite, "non-finite transform");
                check("random-access render kind", first.kind == WorldIndex.KIND_STATIC
                    || first.kind == WorldIndex.KIND_DYNAMIC, "kind " + first.kind);
            }

            int positiveDeterminants = 0;
            int negativeDeterminants = 0;
            int zeroDeterminants = 0;
            int[] determinantMagnitude = new int[12];
            WorldIndex.RenderCursor all = index.renderRecords();
            while (all.next()) {
                if (all.kind != WorldIndex.KIND_STATIC && all.kind != WorldIndex.KIND_DYNAMIC) continue;
                String resource = index.string(all.resourceId).toLowerCase().replace('\\', '/');
                if (!resource.endsWith(".xcmsh") && !resource.endsWith(".xlmsh")) continue;
                double determinant = determinant3(G3Transforms.worldBakedMatrix(all.matrix12()));
                double magnitude = Math.abs(determinant);
                if (magnitude > 0) {
                    int bucket = (int) Math.max(0, Math.min(determinantMagnitude.length - 1,
                        Math.floor(Math.log10(magnitude)) + 8));
                    determinantMagnitude[bucket]++;
                }
                if (determinant > 1e-7) positiveDeterminants++;
                else if (determinant < -1e-7) negativeDeterminants++;
                else zeroDeterminants++;
            }
            System.out.println("determinant histogram: negative=" + negativeDeterminants
                + " zero=" + zeroDeterminants + " positive=" + positiveDeterminants
                + " log10(abs)+8 buckets=" + java.util.Arrays.toString(determinantMagnitude));
            check("xcmsh/xlmsh placement determinant signs consistent", positiveDeterminants == 0,
                positiveDeterminants + " positive determinants");
            check("xcmsh/xlmsh determinant histogram stable", negativeDeterminants == 107342 && zeroDeterminants == 4577,
                "negative=" + negativeDeterminants + " zero=" + zeroDeterminants);
        }

        System.out.println("WorldIndexTests: " + passed + " passed, " + failed + " failed");
        return failed;
    }

    @Test
    void worldIndexRegressionSuite() throws Exception {
        Path game = OriginalWorldLoader.GAME_DIRECTORY;
        Path data = Files.isDirectory(game.resolve("Data")) ? game.resolve("Data") : game;
        Assumptions.assumeTrue(Files.exists(data.resolve("Projects_compiled.pak")), "original Gothic 3 data is not installed");
        assertEquals(0, run(game));
    }
}
