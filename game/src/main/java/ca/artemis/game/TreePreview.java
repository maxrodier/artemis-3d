package ca.artemis.game;

import ca.artemis.game.assets.G3Vfs;
import ca.artemis.game.world.speedtree.SptRuntimeTree;

import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Headless single-tree validation, the numeric half of Adanos' asset preview.
 * Builds one species from the original Speedtrees.pak with the Gothic seed
 * and writes per-part vertex/triangle counts to <output>/tree-counts.tsv —
 * directly diffable against the reference engine's lod-meshes.tsv
 * (which lists per-species per-LOD triangle counts).
 *
 * Activated by --tree <species.spt>; combined with --frames 0 the process
 * exits immediately after the dump, no renderer startup.
 */
public class TreePreview {

    public static boolean requested() {
        return System.getProperty("artemis.treePreview") != null;
    }

    /** @return process exit code, or -1 if the species was not found. */
    public static int runHeadless() {
        String species = System.getProperty("artemis.treePreview");
        String outDir = System.getProperty("artemis.captureOutput", "/tmp/artemis-capture");
        long seed = Long.parseLong(System.getProperty("artemis.treeSeed", "1200"));
        Path dataDir = Path.of(System.getProperty("artemis.originalData",
            "/var/home/maxime/.steam/steam/steamapps/common/Gothic 3/Data"));
        try(G3Vfs vfs = G3Vfs.open(dataDir, List.of("Speedtrees"))) {
            String wanted = species.toLowerCase(Locale.ROOT).replace('\\', '/');
            String found = null;
            for(Map.Entry<String, G3Vfs.Asset> e : vfs.assets().entrySet()) {
                String key = e.getKey().toLowerCase(Locale.ROOT).replace('\\', '/');
                if(key.endsWith("/" + wanted) || key.equals(wanted) || key.endsWith(wanted)) {
                    found = e.getValue().name();
                    break;
                }
            }
            if(found == null) {
                System.out.println("[tree] species not found in Speedtrees.pak: " + species);
                return -1;
            }
            byte[] sptBytes = vfs.read(found);
            // decode-time parameters that drive tessellation density
            ca.artemis.game.world.speedtree.SptDebug.dumpDefinition(sptBytes);
            if(System.getProperty("artemis.treeExact") != null) {
                return exactHierarchyProbe(species, sptBytes, seed);
            }
            SptRuntimeTree.Built tree = SptRuntimeTree.build(sptBytes, seed);
            Files.createDirectories(Path.of(outDir));
            try(PrintWriter w = new PrintWriter(Files.newBufferedWriter(Path.of(outDir).resolve("tree-counts.tsv")))) {
                w.println("species\tpart\tvertices\ttriangles");
                dump(w, species, "bark", tree.bark);
                dump(w, species, "leaves", tree.leaves);
                dump(w, species, "fronds", tree.fronds);
            }
            System.out.println("[tree] " + species + " seed=" + seed
                + " bark=" + tree.bark.indices.length / 3 + "tris"
                + " leaves=" + tree.leaves.indices.length / 3 + "tris"
                + " fronds=" + tree.fronds.indices.length / 3 + "tris"
                + " -> " + outDir + "/tree-counts.tsv");
            return 0;
        } catch(Exception e) {
            System.out.println("[tree] build failed: " + e.getMessage());
            e.printStackTrace();
            return -1;
        }
    }

    /** Exact-hierarchy structural probe: per-level branch and section counts
     *  from the reverse-engineered recursion (no mesh, no leaves yet). */
    private static int exactHierarchyProbe(String species, byte[] sptBytes, long seed) {
        try {
            ca.artemis.game.world.speedtree.SptDefinition def =
                ca.artemis.game.world.speedtree.SptDefinition.read(
                    ca.artemis.game.world.speedtree.SptScene.parse(sptBytes));
            // tag 2005 overrides the generation seed (value 1 = use the passed seed);
            // same resolution as SptRuntimeTree.buildExact
            long resolvedSeed = seed;
            if(def.mainSeed != 1 && def.mainSeed != 0) resolvedSeed = def.mainSeed;
            ca.artemis.game.world.speedtree.SptExactGen.Hierarchy h =
                ca.artemis.game.world.speedtree.SptExactGen.buildHierarchy(def, resolvedSeed);
            int[] perLevel = new int[def.levels.size()];
            int sections = 0;
            for(ca.artemis.game.world.speedtree.SptExactGen.Branch b : h.branches) {
                perLevel[b.level]++;
                sections += b.sections.size();
            }
            // branch spine dump for oracle comparison: one row per branch section point
            if(System.getProperty("artemis.treeDumpSpines") != null) {
                Files.createDirectories(Path.of(System.getProperty("artemis.captureOutput", "/tmp/artemis-capture")));
                try(PrintWriter w = new PrintWriter(Files.newBufferedWriter(
                        Path.of(System.getProperty("artemis.captureOutput", "/tmp/artemis-capture")).resolve("spines.tsv")))) {
                    w.println("branch\tlevel\tparent\tsection\tx\ty\tz\tlen\tx100\tweight\tradius\tdir\tframe");
                    for(int bi = 0; bi < h.branches.size(); bi++) {
                        ca.artemis.game.world.speedtree.SptExactGen.Branch b = h.branches.get(bi);
                        for(int si = 0; si < b.sections.size(); si++) {
                            ca.artemis.game.world.speedtree.SptExactGen.Section s = b.sections.get(si);
                            w.println(bi + "\t" + b.level + "\t" + b.parent + "\t" + si
                                + "\t" + s.center[0] + "\t" + s.center[1] + "\t" + s.center[2]
                                + "\t" + b.length + "\t" + b.x + "\t" + b.frondWeight + "\t" + b.initialRadius + "\t" + java.util.Arrays.toString(s.dir) + "\t" + java.util.Arrays.toString(s.frame));
                        }
                    }
                }
            }
            StringBuilder sb = new StringBuilder();
            for(int i = 0; i < perLevel.length; i++) sb.append(" L").append(i).append('=').append(perLevel[i]);
            for(int i = 0; i < def.levels.size(); i++) {
                ca.artemis.game.world.speedtree.SptDefinition.BranchLevel lvl = def.levels.get(i);
                System.out.println("[tree-exact] level " + i + " children=" + lvl.children
                    + " fronds(level=" + def.fronds.level + " enabled=" + def.fronds.enabled
                    + " blades=" + def.fronds.blades + " segments=" + def.fronds.segments + ")");
            }
            double[] lenSum = new double[def.levels.size()];
            int[] lenN = new int[def.levels.size()];
            for(ca.artemis.game.world.speedtree.SptExactGen.Branch b : h.branches) {
                lenSum[b.level] += b.length; lenN[b.level]++;
            }
            StringBuilder lb = new StringBuilder();
            for(int i = 0; i < lenN.length; i++) if(lenN[i] > 0)
                lb.append(" L").append(i).append("len=").append(String.format("%.2f", lenSum[i]/lenN[i]));
            // analytic bark budget: tris = ringSides * segments * 2 per branch
            int[] ring = new int[def.levels.size()];
            int[] segs = new int[def.levels.size()];
            for(int i = 0; i < def.levels.size(); i++) {
                ring[i] = def.levels.get(i).ringSides;
                segs[i] = Math.max(1, def.levels.get(i).segments);
            }
            int barkTris = 0;
            for(ca.artemis.game.world.speedtree.SptExactGen.Branch b : h.branches)
                barkTris += (2 * ring[b.level] + 1) * segs[b.level];
            // leaf budget: leaf-level children count per parent (frequency semantics)
            int leafCount = 0;
            int leafLvl = h.leafLevel;
            if(leafLvl > 0 && leafLvl < def.levels.size()
                    && def.levels.get(leafLvl).children != null) {
                float freq = def.levels.get(leafLvl).children.count();
                for(ca.artemis.game.world.speedtree.SptExactGen.Branch b : h.branches) {
                    if(b.level == leafLvl - 1) {
                        leafCount += (int) Math.max(0, Math.floor(
                            (double) b.length * ((double) freq / (double) h.treeSize)));
                    }
                }
            }
            System.out.println("[tree-exact] budget bark=" + barkTris
                + " leafCandidates=" + leafCount
                + " leafTrisIfAllAccepted=" + (leafCount * 2)
                + " leafAccepted=" + h.leafAccepted);
            System.out.println("[tree-exact] lengths" + lb);
            ca.artemis.game.world.speedtree.SptExactMesh.Mesh exactMesh =
                ca.artemis.game.world.speedtree.SptExactMesh.build(h, def);
            System.out.println("[tree-exact] mesh bark=" + exactMesh.bark.triangles() + "t/" + exactMesh.bark.vertices() + "v"
                + " fronds=" + exactMesh.fronds.triangles() + "t/" + exactMesh.fronds.vertices() + "v"
                + " leaves=" + exactMesh.leaves.triangles() + "t/" + exactMesh.leaves.vertices() + "v"
                + " total=" + (exactMesh.bark.triangles() + exactMesh.fronds.triangles() + exactMesh.leaves.triangles()));
            for(int ml = 0; ml < ca.artemis.game.world.speedtree.SptExactMesh.meshLodCount(def); ml++) {
                ca.artemis.game.world.speedtree.SptExactMesh.Mesh lm = ca.artemis.game.world.speedtree.SptExactMesh.build(h, def, ml);
                System.out.println("[tree-lod] " + ml + " bark=" + lm.bark.triangles() + " fronds=" + lm.fronds.triangles()
                    + " leaves=" + lm.leaves.triangles() + " total=" + (lm.bark.triangles() + lm.fronds.triangles() + lm.leaves.triangles()));
            }
            Files.createDirectories(Path.of(System.getProperty("artemis.captureOutput", "/tmp/artemis-capture")));
            Files.write(Path.of(System.getProperty("artemis.captureOutput", "/tmp/artemis-capture")).resolve("leafshades.txt"),
                h.leaves.stream().map(l -> Integer.toString(Math.round(l.shade * 255f))).toList());
            try(PrintWriter ow = new PrintWriter(Files.newBufferedWriter(Path.of(System.getProperty("artemis.captureOutput", "/tmp/artemis-capture")).resolve("exactmesh.obj")))) {
                String[] names = {"bark", "fronds", "leaves"};
                ca.artemis.game.world.speedtree.SptExactMesh.Part[] parts = {exactMesh.bark, exactMesh.fronds, exactMesh.leaves};
                int voff = 1;
                for (int pi = 0; pi < 3; pi++) {
                    ca.artemis.game.world.speedtree.SptExactMesh.Part p = parts[pi];
                    ow.println("o " + names[pi]);
                    for (int i = 0; i < p.positions.length; i += 3)
                        ow.println("v " + p.positions[i] + " " + p.positions[i+1] + " " + p.positions[i+2]);
                    for (int i = 0; i < p.uvs.length; i += 2)
                        ow.println("vt " + p.uvs[i] + " " + p.uvs[i+1]);
                    for (int i = 0; i < p.normals.length; i += 3)
                        ow.println("vn " + p.normals[i] + " " + p.normals[i+1] + " " + p.normals[i+2]);
                    for (int i = 0; i < p.indices.length; i += 3)
                        ow.println("f " + (p.indices[i]+voff) + " " + (p.indices[i+1]+voff) + " " + (p.indices[i+2]+voff));
                    voff += p.vertices();
                }
            } catch (Exception e) { System.out.println("[tree-exact] obj dump failed: " + e.getMessage()); }
            System.out.println("[tree-exact] " + species + " seed=" + seed
                + " resolvedSeed=" + resolvedSeed
                + " treeSize=" + h.treeSize
                + " branches=" + h.branches.size()
                + " sections=" + sections
                + " leafLevel=" + h.leafLevel
                + sb);
            return 0;
        } catch(Throwable t) {
            System.out.println("[tree-exact] failed: " + t);
            t.printStackTrace();
            return -1;
        }
    }

    private static void dump(PrintWriter w, String species, String part, SptRuntimeTree.Part p) {
        w.println(species + "\t" + part + "\t" + vertexCount(p) + "\t" + p.indices.length / 3);
    }

    private static int vertexCount(SptRuntimeTree.Part p) {
        int max = -1;
        for(int idx : p.indices) max = Math.max(max, idx);
        return max + 1;
    }
}
