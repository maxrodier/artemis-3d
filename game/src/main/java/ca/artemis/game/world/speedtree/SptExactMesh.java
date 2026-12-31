package ca.artemis.game.world.speedtree;

import java.util.ArrayList;
import java.util.List;

/**
 * Mesh geometry for the exact-generation hierarchy (SptExactGen).
 *
 * Semantics reverse-engineered from adanos (see adanos_re/reverse_engineered_source):
 *  - branches carrying frond records (byte +0x6c) get NO bark tube — fronds replace bark
 *  - bark tube: ringSides+1 verts per ring, one ring per section, quads between rings
 *  - leaf cards: one quad per accepted leaf (4 verts, 2 tris)
 *  - frond ribbons (mode 1): profile of 2n-1 points extruded along the branch sections;
 *    for n=2 the cross-section is 3 points wide
 *
 * Positions/counts follow the exact hierarchy stream; leaf corner offsets use the
 * decoded SpeedTreeRT rotation table and match the Adanos mesh captures.
 */
public final class SptExactMesh {

    public static final class Part {
        public float[] positions;
        public float[] normals;
        public float[] uvs;
        public float[] centers;   // billboard anchor per vertex (the position itself for solid geometry)
        public float[] shades;    // grey vertex colour
        public int[] indices;
        public int triangles() { return indices.length / 3; }
        public int vertices() { return positions.length / 3; }
    }

    public static final class Mesh {
        public Part bark = new Part();
        public Part leaves = new Part();
        public Part fronds = new Part();
    }

    static final class Acc {
        List<Float> pos = new ArrayList<>();
        List<Float> nrm = new ArrayList<>();
        List<Float> uv = new ArrayList<>();
        List<Integer> idx = new ArrayList<>();
        List<Float> centers = new ArrayList<>();
        List<Float> shades = new ArrayList<>();
        int vert() { return pos.size() / 3; }
        void v(float x, float y, float z, float nx, float ny, float nz, float u, float vv) {
            card(x, y, z, nx, ny, nz, u, vv, x, y, z, 1f);
        }
        void card(float x, float y, float z, float nx, float ny, float nz, float u, float vv,
                  float cx, float cy, float cz, float shade) {
            centers.add(cx); centers.add(cy); centers.add(cz);
            shades.add(shade);
            pos.add(x); pos.add(y); pos.add(z);
            nrm.add(nx); nrm.add(ny); nrm.add(nz);
            uv.add(u); uv.add(vv);
        }
        void tri(int a, int b, int c) { idx.add(a); idx.add(b); idx.add(c); }
        Part finish() {
            Part p = new Part();
            p.positions = toF(pos); p.normals = toF(nrm); p.uvs = toF(uv);
            p.centers = toF(centers); p.shades = toF(shades);
            p.indices = idx.stream().mapToInt(Integer::intValue).toArray();
            return p;
        }
        static float[] toF(List<Float> l) {
            float[] out = new float[l.size()];
            for (int i = 0; i < out.length; i++) out[i] = l.get(i);
            return out;
        }
    }

    public static Mesh build(SptExactGen.Hierarchy tree, SptDefinition def) {
        return build(tree, def, 0);
    }

    /** Number of generated mesh LODs (the card row is not included): min(leafLodCount, 4). */
    public static int meshLodCount(SptDefinition def) {
        return Math.min(Math.max(1, def.leafSettings.lodCount), 4);
    }

    /** Proportional internal LOD index for a mesh LOD: floor(meshLod * internalCount / leafCount), clamped. */
    static int internalLod(int meshLod, int internalCount, int leafCount) {
        if (internalCount <= 1) return 0;
        return Math.min(internalCount - 1, meshLod * internalCount / Math.max(1, leafCount));
    }

    public static Mesh build(SptExactGen.Hierarchy tree, SptDefinition def, int meshLod) {
        int leafCount = Math.max(1, def.leafSettings.lodCount);
        int lod = Math.min(meshLod, leafCount - 1);
        int branchLod = internalLod(lod, Math.max(1, def.branchLod.count), leafCount);
        int frondLod = internalLod(lod, Math.max(1, def.fronds.lodCount), leafCount);
        Mesh mesh = new Mesh();
        Acc bark = new Acc();
        Acc fronds = new Acc();
        boolean frondsEnabled = def.fronds.enabled;
        // adanos buildSptFrondLods: per-branch weight accumulation decides which
        // frond-carrying branches are active in each LOD — LOD0 already drops some.
        // the LOD passes keep consuming the generation stream in this order:
        // branch selection, leaf pair reduction, frond selection, frond profiles
        SptExact.Random stream = tree.stream.copy();
        // buildSptBranchLods runs before leaf reduction in the stored-tree build;
        // all of its randomness is in the initial priority preparation.
        java.util.Set<Integer> activeBranches = branchLodSet(tree, def, branchLod, stream);
        List<List<SptExactGen.Leaf>> leafLevels = advanceLeafLods(tree, def, stream);
        List<Integer> activeFronds = frondLodOrder(tree, def, frondLod, stream);
        // ribbons are emitted, and draw their profile noise, in LOD selection order
        for (int bi : activeFronds) buildFrondRibbon(fronds, tree.branches.get(bi), def, stream);
        // adanos buildSptTreeSurfaces: flares are constructed per bark-carrying
        // branch in surface order, consuming the shared CRT stream — branches
        // replaced by fronds do not consume draws.
        CrtStream crt = new CrtStream(1);
        java.util.Map<Integer, float[][]> branchFlares = new java.util.HashMap<>();
        for (int bi = 0; bi < tree.branches.size(); bi++) {
            SptExactGen.Branch b = tree.branches.get(bi);
            boolean frondBranch = b.frondCarrier;
            if (!frondBranch && def.levels.get(b.level).flare.count > 0) {
                branchFlares.put(bi, buildFlares(def.levels.get(b.level).flare, crt));
            }
        }
        for (int bi = 0; bi < tree.branches.size(); bi++) {
            SptExactGen.Branch b = tree.branches.get(bi);
            boolean frondBranch = b.frondCarrier;
            if (!frondBranch && activeBranches.contains(bi)) {
                buildBarkTube(bark, b, def, tree.treeSize, branchFlares.getOrDefault(bi, new float[0][]));
            }
        }
        mesh.bark = bark.finish();
        mesh.fronds = fronds.finish();
        mesh.leaves = buildLeafCards(leafLevels.get(lod), def, 1f + (float) ((double) def.leafSettings.lodSizeStep * lod));
        return mesh;
    }

    /**
     * adanos::buildSptBranchLods over the branches that carry bark. Weight is the
     * bit-hack arc length times the radius sum of each segment. Branches within
     * autoDelta of the heaviest are always kept; the rest sort by weight blended
     * towards the maximum by one noise draw. LOD0 may already drop branches.
     */
    static java.util.Set<Integer> branchLodSet(SptExactGen.Hierarchy tree, SptDefinition def, int lod,
                                               SptExact.Random rng) {
        SptDefinition.BranchLod settings = def.branchLod;
        List<Integer> carriers = new ArrayList<>();
        float[] weight = new float[tree.branches.size()];
        float max = 0f, total = 0f;
        for (int bi = 0; bi < tree.branches.size(); bi++) {
            SptExactGen.Branch b = tree.branches.get(bi);
            if (b.frondCarrier) continue;
            float w = 0f;
            for (int i = 1; i < b.sections.size(); i++) {
                SptExactGen.Section p = b.sections.get(i - 1), c = b.sections.get(i);
                float dx = c.center[0] - p.center[0], dy = c.center[1] - p.center[1], dz = c.center[2] - p.center[2];
                int bits = Float.floatToRawIntBits(dz * dz + dx * dx + dy * dy);
                w = Float.intBitsToFloat((bits >>> 1) + 0x1fc00000) * (c.radius + p.radius) + w;
            }
            weight[bi] = w;
            total += w;
            max = Math.max(max, w);
            carriers.add(bi);
        }
        List<Integer> locked = new ArrayList<>(), sorted = new ArrayList<>();
        float[] priority = new float[weight.length];
        for (int bi : carriers) {
            if (max * (1f - settings.autoDelta) < weight[bi]) {
                locked.add(bi);
            } else {
                float r = rng.next() * settings.randomness;
                priority[bi] = Math.max(0f, (float) ((double) (1f - r) * weight[bi] + (double) max * r));
                sorted.add(bi);
            }
        }
        sorted.sort((a, b) -> Float.compare(priority[b], priority[a]));
        java.util.Collections.reverse(locked);
        locked.addAll(sorted);
        float target = total;
        if (settings.count > 1) {
            float at = (float) ((double) Math.min(lod, settings.count - 1) / (settings.count - 1));
            target = (at * (settings.last - settings.first) + settings.first) * total;
        }
        java.util.Set<Integer> out = new java.util.HashSet<>();
        float sum = 0f;
        for (int bi : locked) {
            if (!(sum < target)) break;
            out.add(bi);
            sum += weight[bi];
        }
        return out;
    }

    /**
     * adanos::buildSptFrondLods — branches with weight > maxW*(1-autoDelta) are
     * locked into every LOD; the rest are priority-sorted with one rng draw each
     * (priority = (1-r*rand)*w + r*rand*maxW^2, descending — comparator direction
     * inferred). Per-LOD count scans the master ordering accumulating weights
     * until fraction*totalWeight, fractions lerped first..last across the LODs.
     * The draws continue the generation stream after the leaf LOD reduction
     * (oracle-validated: DouglasFir LOD0 matches 52/52 active fronds).
     * Returns branch indices (into tree.branches) active at the requested LOD, in
     * selection order, and leaves rng after the priority draws.
     */
    static List<Integer> frondLodOrder(SptExactGen.Hierarchy tree, SptDefinition def, int lod, SptExact.Random rng) {
        List<Integer> out = new ArrayList<>();
        if (!def.fronds.enabled) return out;
        java.util.List<Integer> carriers = new java.util.ArrayList<>();
        java.util.List<Float> weights = new java.util.ArrayList<>();
        for (int bi = 0; bi < tree.branches.size(); bi++) {
            SptExactGen.Branch b = tree.branches.get(bi);
            if (b.frondCarrier) {
                carriers.add(bi);
                weights.add(b.frondWeight);
            }
        }
        if (carriers.isEmpty()) return out;
        float maxW = 0f, sumW = 0f;
        for (float w : weights) {
            sumW += w;
            if (w > maxW) maxW = w;
        }
        float lockThreshold = maxW * (1.0f - def.fronds.lodAutoDelta);
        java.util.List<Integer> locked = new java.util.ArrayList<>();
        java.util.List<Integer> candidates = new java.util.ArrayList<>();
        float[] priority = new float[weights.size()];
        for (int i = 0; i < weights.size(); i++) {
            float w = weights.get(i);
            if (lockThreshold < w) {
                locked.add(i);
            } else {
                float r = rng.next();
                priority[i] = (1.0f - r * def.fronds.lodRandomness) * w
                        + r * def.fronds.lodRandomness * maxW * maxW;
                candidates.add(i);
            }
        }
        java.util.List<Integer> sorted = new java.util.ArrayList<>(candidates);
        sorted.sort((a, b2) -> Float.compare(priority[b2], priority[a]));
        java.util.List<Integer> master = new java.util.ArrayList<>();
        for (int i = locked.size() - 1; i >= 0; i--) master.add(locked.get(i));
        master.addAll(sorted);
        int lodCount = Math.max(1, def.fronds.lodCount);
        int clamped = Math.min(lod, lodCount - 1);
        float first = def.fronds.lodFractionFirst;
        float fraction = first;
        if (lodCount > 1) {
            fraction = (float) ((double) clamped / (double) (lodCount - 1))
                    * (def.fronds.lodFractionLast - first) + first;
        }
        float target = fraction * sumW;
        int count = 0;
        if (0.0f < target && !master.isEmpty()) {
            float sum = 0f;
            int at = 0;
            while (true) {
                sum += weights.get(master.get(at));
                count++;
                if (at + 1 == master.size()) break;
                at++;
                if (!(sum <= target)) break;
            }
        }
        for (int i = 0; i < count && i < master.size(); i++) {
            out.add(carriers.get(master.get(i)));
        }
        return out;
    }

    /**
     * adanos::buildSptLeafLods, which runs before the frond LODs: each coarser level
     * merges leaf pairs and draws once per pair. Returns the leaf records of every
     * level (entry 0 is the original leaves). Merged records inherit the first
     * leaf of the pair, moved to the pair midpoint plus the origin lift.
     */
    static List<List<SptExactGen.Leaf>> advanceLeafLods(SptExactGen.Hierarchy tree, SptDefinition def, SptExact.Random rng) {
        SptDefinition.LeafSettings settings = def.leafSettings;
        float largest = -1f;
        for (SptDefinition.LeafMap map : def.leafMaps) {
            float w = leafDim(map.relativeWidth, map.absoluteWidth, def.size);
            float h = leafDim(map.relativeHeight, map.absoluteHeight, def.size);
            largest = Math.max(largest, Math.max(w, h) * settings.spacing);
        }
        float threshold = largest == -1f ? 100f : 10f * largest;
        List<List<SptExactGen.Leaf>> levels = new ArrayList<>();
        List<SptExactGen.Leaf> current = tree.leaves;
        levels.add(current);
        for (int lod = 1; lod < settings.lodCount; lod++) {
            float grow = (float) ((double) settings.lodSizeStep * lod + 1.0);
            List<float[]> centers = new ArrayList<>();
            for (SptExactGen.Leaf l : current) centers.add(l.placement.pos);
            List<SptExactGen.Leaf> merged = new ArrayList<>();
            for (int[] pair : pairLeaves(centers, threshold)) {
                if (!(settings.lodKeepThreshold < rng.next())) continue;
                SptExactGen.Leaf src = current.get(pair[0]);
                float[] a = centers.get(pair[0]), b = centers.get(pair[1]);
                SptDefinition.LeafMap map = def.leafMaps.get(src.type);
                float h = leafDim(map.relativeHeight, map.absoluteHeight, def.size);
                float lift = (float) ((map.originY - 0.5) * grow * h * 0.5);
                SptExactGen.Leaf m = new SptExactGen.Leaf();
                m.shade = src.shade; m.normal = src.normal; m.type = src.type;
                m.variant = src.variant; m.orientationIndex = src.orientationIndex;
                SptExactGen.LeafPlacement pl = new SptExactGen.LeafPlacement();
                pl.offsetLen = src.placement.offsetLen; pl.spinDeg = src.placement.spinDeg;
                System.arraycopy(src.placement.frame, 0, pl.frame, 0, 9);
                System.arraycopy(src.placement.dir, 0, pl.dir, 0, 3);
                pl.pos[0] = (a[0] + b[0]) * 0.5f; pl.pos[1] = (a[1] + b[1]) * 0.5f; pl.pos[2] = (a[2] + b[2]) * 0.5f + lift;
                m.placement = pl;
                merged.add(m);
            }
            current = merged;
            levels.add(current);
        }
        return levels;
    }

    /**
     * adanos::pairSptLeaves: every leaf takes its nearest later partner within the
     * threshold. The scan stops at the first already-taken candidate, and a leaf
     * that is itself taken still looks for a partner (both as in the binary).
     * Distances use the bit-hack square root.
     */
    static List<int[]> pairLeaves(List<float[]> centers, float threshold) {
        List<int[]> pairs = new ArrayList<>();
        boolean[] taken = new boolean[centers.size()];
        for (int i = 0; i < centers.size(); i++) {
            float[] a = centers.get(i);
            float best = Float.MAX_VALUE;
            int partner = -1;
            for (int j = i + 1; j < centers.size() && !taken[j]; j++) {
                float[] b = centers.get(j);
                float dx = b[0] - a[0], dy = b[1] - a[1], dz = b[2] - a[2];
                float dist = Float.intBitsToFloat((Float.floatToRawIntBits(dz * dz + dx * dx + dy * dy) >>> 1) + 0x1fc00000);
                if (dist < best && dist < threshold) {
                    best = dist;
                    partner = j;
                }
            }
            if (partner >= 0) {
                taken[partner] = true;
                pairs.add(new int[] {i, partner});
            }
        }
        return pairs;
    }

    /** adanos SptCrtRandom: the MSVC rand() LCG as a shared mutable stream. The
     * initial state is 1 — validated against the oracle capture: the sequence
     * starting at state 1 reproduces every oracle ring radius exactly, and the
     * .spt flare seed does not appear to reseed it. */
    static final class CrtStream {
        int state;
        CrtStream(int seed) { state = seed; }
        /** one MSVC rand() output: state = state*214013+2531011, out = (state>>>16)&0x7fff */
        int next() {
            state = state * 0x343fd + 0x269ec3;
            return (state >>> 16) & 0x7fff;
        }
    }

    static final float FLARE_TWO_PI = 6.2831854820251465f;
    static final float FLARE_NEG_TWO_PI = -6.2831854820251465f;
    static final double FLARE_TWO_PI_D = 6.283185720443725;
    static final float FLARE_PI = 3.1415927410125732f;

    /** adanos::buildSptFlares — per-flare [center, width, radialExp, length, lengthExp, amplitude]
     * constructed from count*4+1 CRT draws. Draw i*4+1 angles, +2 width, +3 length, +4 amplitude. */
    static float[][] buildFlares(SptDefinition.Flare s, CrtStream crt) {
        int count = s.count;
        float[][] out = new float[count][6];
        if (count == 0) return out;
        int[] t = new int[count * 4 + 1];
        for (int i = 0; i < t.length; i++) t[i] = crt.next();
        float initial = (t[0] / 32767.0f) * FLARE_TWO_PI;
        float spacing = FLARE_TWO_PI / count;
        for (int i = 0; i < count; i++) {
            float jb = s.balance * spacing;
            float anglepart = (t[1 + 4 * i] / 32767.0f) * (spacing - jb) + jb;
            double angd = (double) initial + (double) anglepart * (double) i;
            float center = (float) angd;
            if (angd > FLARE_TWO_PI_D) center = center + FLARE_NEG_TWO_PI;
            float lo = s.influence - s.influenceVariance;
            float width = (lo + ((s.influence + s.influenceVariance) - lo) * (t[2 + 4 * i] / 32767.0f)) / 57.295780181884766f;
            float llo = s.length - s.lengthVariance;
            float leng = llo + ((s.length + s.lengthVariance) - llo) * (t[3 + 4 * i] / 32767.0f);
            float alo = s.distance - s.distanceVariance;
            float amp = alo + ((s.distance + s.distanceVariance) - alo) * (t[4 + 4 * i] / 32767.0f);
            out[i][0] = center;
            out[i][1] = width;
            out[i][2] = s.radialExponent;
            out[i][3] = leng;
            out[i][4] = s.lengthExponent;
            out[i][5] = amp;
        }
        return out;
    }

    /** adanos::evaluateSptFlare — angular-distance falloff times height falloff, or 0. */
    static float evaluateFlare(float[] fl, float angle, float h) {
        float center = fl[0], width = fl[1];
        float diff = Math.abs(angle - center);
        float aa = angle, cc = center;
        if (diff > FLARE_PI) {
            if (angle < center) aa = angle + FLARE_TWO_PI;
            else cc = center + FLARE_TWO_PI;
            diff = Math.abs(aa - cc);
        }
        if (diff < width && h < fl[3]) {
            float inner = (float) (1.0 - (double) diff / (double) width);
            float radial = (float) Math.pow((double) inner, (double) fl[2]);
            float axialInner = (fl[3] - h) / fl[3];
            float axial = (float) Math.pow((double) axialInner, (double) fl[4]);
            return axial * fl[5] * radial;
        }
        return 0.0f;
    }

    /**
     * adanos bark tube: (ringSides+1) verts per ring, one ring per branch section,
     * quads between adjacent rings (2 tris per quad). Ring frames come from the
     * section frame (columns: tangent/binormal around the axis).
     */
    static void buildBarkTube(Acc acc, SptExactGen.Branch b, SptDefinition def, float treeSize, float[][] flares) {
        int ringSides = Math.max(3, def.levels.get(b.level).ringSides);
        int nsec = b.sections.size();
        if (nsec < 2) return;
        // adanos sampleSptFlareSums/sampleSptBranchRing: vertex angles by float
        // accumulation of 1/ringSides, evaluated per ring at the section's
        // parametric height fraction; radius scaled by (1 + flareSum).
        float[] angles = new float[ringSides + 1];
        float acc2 = 0.0f;
        float angleStep = 1.0f / ringSides;
        for (int k = 0; k <= ringSides; k++) {
            angles[k] = acc2 * FLARE_TWO_PI;
            acc2 = acc2 + angleStep;
        }
        SptDefinition.BranchLevel level = def.levels.get(b.level);
        float spacingExp = level.sectionSpacing;
        // adanos::resolveSptBranchUv: relative tiling scales with the branch
        float uTile = level.barkUAbsolute ? level.barkUTiling
                : (float) ((double) level.barkUTiling * b.baseRadius * 6.2831854820251465);
        float vTile = level.barkVAbsolute ? level.barkVTiling
                : (float) ((double) level.barkVTiling * ((double) b.length / treeSize));
        float twist = (b.seed & 1) != 0 ? -level.barkTwist : level.barkTwist;
        float offset = level.barkVOffset ? (float) (b.azimuth + 0.5 + b.x) : 0f;
        int base = acc.vert();
        for (int s = 0; s < nsec; s++) {
            SptExactGen.Section sec = b.sections.get(s);
            float hFrac = (float) Math.pow((double) (float) ((double) s / (double) (nsec - 1)), (double) spacingExp);
            // per-vertex flare sums for this ring height
            float[] sums = new float[ringSides + 1];
            if (flares.length != 0) {
                for (int r = 0; r <= ringSides; r++) {
                    float sum = 0.0f;
                    for (float[] fl : flares) sum = evaluateFlare(fl, angles[r], hFrac) + sum;
                    sums[r] = sum;
                }
            }
            // section frame columns 1,2 span the ring plane; column 0 is the axis
            for (int r = 0; r <= ringSides; r++) {
                float ca = (float) Math.cos((double) angles[r]), sa = (float) Math.sin((double) angles[r]);
                float nx = sec.frame[3] * ca + sec.frame[6] * sa;
                float ny = sec.frame[4] * ca + sec.frame[7] * sa;
                float nz = sec.frame[5] * ca + sec.frame[8] * sa;
                float scaled = sec.radius * (1.0f + sums[r]);
                float x = sec.center[0] + nx * scaled;
                float y = sec.center[1] + ny * scaled;
                float z = sec.center[2] + nz * scaled;
                acc.v(x, y, z, nx, ny, nz,
                        (float) ((double) twist * hFrac + (double) (uTile * ((float) r / ringSides))),
                        (float) ((double) vTile * ((double) offset + hFrac)));
            }
        }
        // adanos buildSptBranchStrip + assembleSptBranchMesh: the index list is a
        // triangle strip — per ring pair, (nextRing_k, curRing_k) for k = 0..ringSides,
        // then the first next-ring vertex repeated twice as a seam. Conversion scans
        // consecutive triplets and keeps those with three distinct indices, which
        // yields 2*ringSides+1 triangles per segment: the +1 is a zero-area seam
        // triangle with distinct indices that survives the filter. Reproduced exactly
        // because the reference triangle counts include it.
        int stride = ringSides + 1;
        for (int s = 0; s < nsec - 1; s++) {
            int[] strip = new int[2 * (ringSides + 1) + 2];
            int at = 0;
            for (int r = 0; r <= ringSides; r++) {
                strip[at++] = base + (s + 1) * stride + r;
                strip[at++] = base + s * stride + r;
            }
            strip[at++] = base + (s + 1) * stride;
            strip[at] = base + (s + 1) * stride;
            for (int i = 0; i + 2 < strip.length; i++) {
                int ia = strip[i], ib = strip[i + 1], ic = strip[i + 2];
                if (ia == ib || ia == ic || ib == ic) continue;
                if ((i & 1) == 0) acc.tri(ia, ib, ic);
                else acc.tri(ib, ia, ic);
            }
        }
    }

    /**
     * adanos::buildSptFronds mode 0: `blades` flat strips through the branch,
     * spread over 180 degrees. Each row spans the radius to both sides along the
     * rolled frame's side axis, averaged with the previous segment's; the last
     * row keeps the previous segment's frame.
     */
    static void buildFrondBlades(Acc acc, SptExactGen.Branch b, int blades,
                                 float u0, float v0, float u1, float v1) {
        int nsec = b.sections.size();
        for (int k = 0; k < blades; k++) {
            float angle = (float) (k * (double) (180f / blades) + b.frondRoll);
            int vb = acc.vert();
            for (int s = 0; s < nsec; s++) {
                float[] p = b.sections.get(s).center;
                float[] base = b.sections.get(0).center;
                float[] tip = b.sections.get(Math.max(1, s)).center;
                float nx = tip[0] - base[0], ny = tip[1] - base[1], nz = tip[2] - base[2];
                float invLen = (float) (1.0 / Math.sqrt(nx * nx + ny * ny + nz * nz));
                nx *= invLen; ny *= invLen; nz *= invLen;
                float[] f = rolled(b.sections.get(Math.min(s, nsec - 2)).frame, angle);
                float[] g = rolled(b.sections.get(Math.max(0, Math.min(s - 1, nsec - 2))).frame, angle);
                float v = v0 + (v1 - v0) * s / (nsec - 1);
                for (int side = 1; side >= -1; side -= 2) {
                    float w = side * b.frondRadius * 0.5f;
                    acc.v(p[0] + (f[3] + g[3]) * w, p[1] + (f[4] + g[4]) * w, p[2] + (f[5] + g[5]) * w,
                            nx, ny, nz, side > 0 ? u1 : u0, v);
                }
            }
            for (int s = 0; s < nsec - 1; s++) {
                int i0 = vb + s * 2;
                acc.tri(i0, i0 + 2, i0 + 1);
                acc.tri(i0 + 1, i0 + 2, i0 + 3);
            }
        }
    }

    /** frame * rotationX(degrees), column-major. */
    private static float[] rolled(float[] f, float degrees) {
        if (degrees == 0f) return f;
        double a = degrees / 57.29578f;
        float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
        float[] out = f.clone();
        for (int r = 0; r < 3; r++) {
            out[3 + r] = f[3 + r] * cos + f[6 + r] * sin;
            out[6 + r] = f[6 + r] * cos - f[3 + r] * sin;
        }
        return out;
    }

    /**
     * adanos::buildSptFronds mode 1, oracle-validated on DouglasFir. The
     * cross-section is a profile of (0, across, height) points in branch-frame
     * space: n points from edge to center, mirrored. Each section vertex is the
     * point transformed by that section's frame and by the previous section's,
     * averaged (the SDK's strip averaging). Radius and roll come from the
     * branch's frond record. Every profile evaluation draws its own curve noise and heights are
     * relative to a first draw at the center.
     */
    static void buildFrondRibbon(Acc acc, SptExactGen.Branch b, SptDefinition def, SptExact.Random rng) {
        int nsec = b.sections.size();
        if (nsec < 2) return;
        float radius = b.frondRadius;
        float[] region = b.frondTexture < def.fronds.quads.size()
                ? def.fronds.quads.get(b.frondTexture) : new float[] {0, 0, 1, 1};
        float u0 = region[0], v0 = region[1], u1 = region[2], v1 = region[3];
        if (def.fronds.mode == 0) {
            buildFrondBlades(acc, b, def.fronds.blades, u0, v0, u1, v1);
            return;
        }
        int n = Math.max(2, def.fronds.segments);
        int cols = 2 * n - 1;
        float um = (u0 + u1) * 0.5f;
        float origin = SptExact.curve(def.fronds.profile, 0f, rng.next());
        float[] across = new float[cols], height = new float[cols];
        for (int i = 0; i < n; i++) {
            float t = (float) (1.0 - (double) i / (n - 1));
            height[i] = height[cols - 1 - i] = (SptExact.curve(def.fronds.profile, t, rng.next()) - origin) * radius;
            across[i] = -t * radius;
            across[cols - 1 - i] = t * radius;
        }
        // 2D profile normals: perpendicular to the segment (ends) or to the
        // mean of the two adjacent segment angles
        float[] ny2 = new float[cols], nz2 = new float[cols];
        for (int c = 0; c < cols; c++) {
            int a = Math.max(0, c - 1), e = Math.min(cols - 1, c + 1);
            double before = Math.atan2(height[Math.max(1, c)] - height[a], across[Math.max(1, c)] - across[a]);
            double after = Math.atan2(height[e] - height[Math.min(cols - 2, c)], across[e] - across[Math.min(cols - 2, c)]);
            double angle = (before + after) * 0.5 + Math.PI / 2;
            ny2[c] = (float) Math.cos(angle);
            nz2[c] = (float) Math.sin(angle);
        }
        int vb = acc.vert();
        for (int s = 0; s < nsec; s++) {
            float[] p = b.sections.get(s).center;
            float[] f = rolled(b.sections.get(s).frame, b.frondRoll);
            float[] g = rolled(b.sections.get(Math.max(0, s - 1)).frame, b.frondRoll);
            float v = v0 + (v1 - v0) * s / (nsec - 1);
            for (int c = 0; c < cols; c++) {
                float y = across[c], z = height[c];
                float[] nx = new float[3];
                for (int k = 0; k < 3; k++) nx[k] = (f[3 + k] + g[3 + k]) * ny2[c] + (f[6 + k] + g[6 + k]) * nz2[c];
                float len = (float) Math.sqrt(nx[0] * nx[0] + nx[1] * nx[1] + nx[2] * nx[2]);
                for (int k = 0; k < 3; k++) nx[k] /= len;
                acc.v(p[0] + ((f[3] + g[3]) * y + (f[6] + g[6]) * z) * 0.5f,
                        p[1] + ((f[4] + g[4]) * y + (f[7] + g[7]) * z) * 0.5f,
                        p[2] + ((f[5] + g[5]) * y + (f[8] + g[8]) * z) * 0.5f,
                        nx[0], nx[1], nx[2], um + (u1 - um) * (radius > 0f ? y / radius : 0f), v);
            }
        }
        // oracle triangulation
        for (int s = 0; s < nsec - 1; s++) {
            for (int c = 0; c < cols - 1; c++) {
                int i0 = vb + s * cols + c, j0 = i0 + cols;
                acc.tri(i0, j0, i0 + 1);
                acc.tri(i0 + 1, j0, j0 + 1);
            }
        }
    }

    /** SpeedTreeRT's 30-entry per-card rotation table (LeafOffsetTable.h). */
    static final double[] LEAF_OFFSET_ANGLES = {
        6, -10, 16, -8, 2, -18, -14, 0, -4, 10,
        -6, 8, 4, -2, 14, -12, 14, -16, 4, -18,
        13, 9, 17, -9, 3, -7, -15, 7, -5, 15
    };

    /**
     * adanos::treeLeafCorners baked corner offsets. The baked card is authored in
     * the renderer's leaf-local axes: x is the view-axis component, y is vertical
     * (positive down on the card), and z is horizontal. At the zero table entry the
     * azimuth baseline is 180 degrees, so the unrotated card spans local y/z.
     * SptRuntimeTree's z-up-to-renderer conversion is an involution with negated x,
     * hence generator-space positions use (-x, z, y) of that baked offset.
     */
    static Part buildLeafCards(List<SptExactGen.Leaf> leaves, SptDefinition def, float grow) {
        Acc acc = new Acc();
        int orientationCount = SptExactGen.LEAF_ORIENTATION_GROUPS;
        for (SptExactGen.Leaf leaf : leaves) {
            float[] c = leaf.placement.pos, n = leaf.normal;
            SptDefinition.LeafMap map = def.leafMaps.get(leaf.type);
            float w = leafDim(map.relativeWidth, map.absoluteWidth, def.size) * grow;
            float h = leafDim(map.relativeHeight, map.absoluteHeight, def.size) * grow;
            // prepareSptLeafCards stores the horizontally mirrored card first for
            // every type: even pool entries are mirrored, odd entries unmirrored.
            boolean mirroredCard = (leaf.variant & 1) == 0;
            float left = mirroredCard ? -map.originX * w : -(1f - map.originX) * w;
            float right = mirroredCard ? (1f - map.originX) * w : map.originX * w;
            float top = -(1f - map.originY) * h;
            float bottom = map.originY * h;
            int angleIndex = leaf.variant * orientationCount + leaf.orientationIndex;
            double azimuth = Math.toRadians(180.0 + LEAF_OFFSET_ANGLES[angleIndex]);
            double pitch = Math.toRadians(LEAF_OFFSET_ANGLES[29 - angleIndex]);
            double sa = Math.sin(azimuth), ca = Math.cos(azimuth);
            double sp = Math.sin(pitch), cp = Math.cos(pitch);
            // Horizontal card axis (left-to-right) and vertical card axis (top-to-bottom).
            double hx = -sa, hz = -ca;
            double dx = -hz * sp, dy = -cp, dz = hx * sp;
            float[] across = {left, right, right, left};
            float[] down = {top, top, bottom, bottom};
            // This array order is the capture/card order LT,RT,RB,LB. The point
            // arrays already carry the matching authored/mirrored UV orientation.
            float[][] uv = (leaf.variant & 1) != 0 ? map.mirroredPoints : map.points;
            int base = acc.vert();
            for (int k = 0; k < 4; k++) {
                double ox = across[k] * hx + down[k] * dx;
                double oy = down[k] * dy;
                double oz = across[k] * hz + down[k] * dz;
                acc.card((float) (c[0] - ox), (float) (c[1] + oz), (float) (c[2] + oy),
                        n[0], n[1], n[2], uv[k][0], uv[k][1], c[0], c[1], c[2], leaf.shade);
            }
            acc.tri(base, base + 1, base + 2);
            acc.tri(base, base + 2, base + 3);
        }
        return acc.finish();
    }

    static float leafDim(float relative, float absolute, float size) {
        return size > 0 && relative != 0 ? relative * size : absolute;
    }
}
