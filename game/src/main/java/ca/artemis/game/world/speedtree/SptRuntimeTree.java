package ca.artemis.game.world.speedtree;

import java.io.IOException;
import java.util.List;

/**
 * Runtime builder for one deterministic SpeedTree variant. It interprets the
 * original .spt parameter bytes directly; no intermediate OBJ or texture
 * conversion is involved. The generator is still the reverse-engineered
 * approximation documented in docs/TREES.md, pending exact CSpeedTreeRT math.
 */
public final class SptRuntimeTree {

    /** Matches the species-scale calibration used by the validated tree pipeline. */
    public static final float GENERATOR_TO_CENTIMETERS = 100f;

    public static final class Part {
        public final float[] positions;
        public final float[] normals;
        public final float[] uvs;
        public final float[] centers;
        public final float[] shades;
        public final int[] indices;

        Part(float[] positions, float[] normals, float[] uvs, float[] centers, float[] shades, int[] indices) {
            this.positions = positions;
            this.normals = normals;
            this.uvs = uvs;
            this.centers = centers;
            this.shades = shades;
            this.indices = indices;
        }

        /** Exact meshes are z-up generator units; the renderer wants y-up centimetres. */
        Part(SptExactMesh.Part mesh) {
            positions = toEngine(mesh.positions, GENERATOR_TO_CENTIMETERS);
            centers = toEngine(mesh.centers, GENERATOR_TO_CENTIMETERS);
            normals = toEngine(mesh.normals, 1f);
            uvs = mesh.uvs;
            shades = mesh.shades;
            indices = mesh.indices;
        }

        private static float[] toEngine(float[] v, float scale) {
            float[] out = new float[v.length];
            for (int i = 0; i < v.length; i += 3) {
                out[i] = -v[i] * scale;
                out[i + 1] = v[i + 2] * scale;
                out[i + 2] = v[i + 1] * scale;
            }
            return out;
        }

        Part(TreeGenerator.Mesh mesh) {
            positions = flattenPositions(mesh.positions);
            centers = flattenPositions(mesh.centers);
            shades = flattenShades(mesh.shades);
            normals = flattenVectors(mesh.normals);
            uvs = flatten2(mesh.uvs);
            indices = new int[mesh.indices.size()];
            for (int i = 0; i < indices.length; i++) indices[i] = mesh.indices.get(i);
        }

        private static float[] flattenPositions(List<float[]> values) {
            float[] out = new float[values.size() * 3];
            for (int i = 0; i < values.size(); i++) {
                float[] value = values.get(i);
                out[i * 3] = value[0] * GENERATOR_TO_CENTIMETERS;
                out[i * 3 + 1] = value[1] * GENERATOR_TO_CENTIMETERS;
                out[i * 3 + 2] = value[2] * GENERATOR_TO_CENTIMETERS;
            }
            return out;
        }

        private static float[] flattenShades(List<Float> values) {
            float[] out = new float[values.size()];
            for (int i = 0; i < values.size(); i++) out[i] = values.get(i);
            return out;
        }

        private static float[] flattenVectors(List<float[]> values) {
            float[] out = new float[values.size() * 3];
            for (int i = 0; i < values.size(); i++) {
                float[] value = values.get(i);
                out[i * 3] = value[0];
                out[i * 3 + 1] = value[1];
                out[i * 3 + 2] = value[2];
            }
            return out;
        }

        private static float[] flatten2(List<float[]> values) {
            float[] out = new float[values.size() * 2];
            for (int i = 0; i < values.size(); i++) {
                out[i * 2] = values.get(i)[0];
                out[i * 2 + 1] = values.get(i)[1];
            }
            return out;
        }
    }

    public static final class Built {
        public Part bark;
        public Part leaves;
        public Part fronds;
        public final String barkMaterial;
        public final String leafMaterial;
        public final String frondMaterial;

        private Built(Built source) {
            barkMaterial = source.barkMaterial;
            leafMaterial = source.leafMaterial;
            frondMaterial = source.frondMaterial;
        }

        Built withParts(Part b, Part l, Part f) {
            Built out = new Built(this);
            out.setParts(b, l, f);
            return out;
        }

        private Built(SptDefinition def) {
            barkMaterial = stem(def.barkTexture);
            String composite = stem(def.compositeTexture);
            leafMaterial = composite.isEmpty() ? "" : composite + "_Leafs";
            frondMaterial = composite.isEmpty() ? "" : composite + "_Fronds";
        }

        private Built(TreeGenerator.Tree tree, SptDefinition def) {
            this(def);
            setParts(new Part(tree.bark), new Part(tree.leaves), new Part(tree.fronds));
        }

        private void setParts(Part b, Part l, Part f) {
            bark = b; leaves = l; fronds = f;
        }

        private static String stem(String path) {
            if (path == null) return "";
            String name = path.replace('\\', '/');
            int slash = name.lastIndexOf('/');
            if (slash >= 0) name = name.substring(slash + 1);
            int dot = name.lastIndexOf('.');
            return dot >= 0 ? name.substring(0, dot) : name;
        }
    }

    private SptRuntimeTree() {}

    /** Exact-generation build: reverse-engineered hierarchy + mesh semantics. */
    public static Built buildExact(byte[] sptBytes, long seed) throws IOException {
        SptScene scene = SptScene.parse(sptBytes);
        long resolvedSeed = seed;
        for (SptParser.Item item : scene.withTag(2005)) {
            long stored = item.word(0);
            if (stored == 0) throw new IOException("dynamic stored SPT seed unsupported");
            if (stored != 1) resolvedSeed = stored;
        }
        SptDefinition def = SptDefinition.read(scene);
        SptExactGen.Hierarchy h = SptExactGen.buildHierarchy(def, resolvedSeed);
        SptExactMesh.Mesh mesh = SptExactMesh.build(h, def);
        Built out = new Built(def);
        out.setParts(new Part(mesh.bark), new Part(mesh.leaves), new Part(mesh.fronds));
        return out;
    }

    /** Every generated mesh LOD (exact trees); a single legacy build otherwise. */
    public static Built[] buildLevels(byte[] sptBytes, long seed) throws IOException {
        TreeMode mode = TreeMode.current();
        if (mode == TreeMode.EXACTV2) {
            Built full = build(sptBytes, seed);
            return SptDerivedLods.build(full);
        }
        if (mode == TreeMode.EXACT) {
            try {
                SptScene scene = SptScene.parse(sptBytes);
                long resolvedSeed = seed;
                for (SptParser.Item item : scene.withTag(2005)) {
                    long stored = item.word(0);
                    if (stored == 0) throw new IOException("dynamic stored SPT seed unsupported");
                    if (stored != 1) resolvedSeed = stored;
                }
                SptDefinition def = SptDefinition.read(scene);
                SptExactGen.Hierarchy h = SptExactGen.buildHierarchy(def, resolvedSeed);
                Built[] out = new Built[SptExactMesh.meshLodCount(def)];
                for (int lod = 0; lod < out.length; lod++) {
                    SptExactMesh.Mesh mesh = SptExactMesh.build(h, def, lod);
                    out[lod] = new Built(def);
                    out[lod].setParts(new Part(mesh.bark), new Part(mesh.leaves), new Part(mesh.fronds));
                }
                return out;
            } catch (RuntimeException e) {
                System.out.println("[tree] exact build failed, legacy fallback: " + e.getMessage());
            }
        }
        return new Built[] {build(sptBytes, seed)};
    }

    public static Built build(byte[] sptBytes, long seed) throws IOException {
        if (TreeMode.current() != TreeMode.LEGACY) {
            try {
                return buildExact(sptBytes, seed);
            } catch (RuntimeException e) {
                System.out.println("[tree] exact build failed, legacy fallback: " + e.getMessage());
            }
        }
        SptScene scene = SptScene.parse(sptBytes);
        long resolvedSeed = seed;
        for (SptParser.Item item : scene.withTag(2005)) {
            long stored = item.word(0);
            if (stored == 0) throw new IOException("dynamic stored SPT seed unsupported");
            if (stored != 1) resolvedSeed = stored;
        }
        SptDefinition def = SptDefinition.read(scene);
        TreeGenerator.Tree tree = new TreeGenerator().generate(def, resolvedSeed);
        return new Built(tree, def);
    }
}
