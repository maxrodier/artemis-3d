package ca.artemis.game.world.speedtree;

import java.util.ArrayList;
import java.util.List;

/**
 * Exact transliteration of the Adanos SpeedTreeRT hierarchy generation, reverse
 * engineered from the adanos.exe decompilation (see adanos_re/reverse_engineered_source).
 *
 * Structural contract (per adanos::buildSptStoredTree / buildSptHierarchy):
 *  - one generation stream per tree: prepareSptGeneration draws the tree size
 *    scalar from a COPY of the seeded state, so the size draw does not consume
 *    the main stream.
 *  - trunk: prepareSptBranch (7 draws) then buildSptSectionChain.
 *  - recursion (depth-first): per parent branch, child count =
 *    trunc(parentLength * frequency / treeSize); per child a frame-local counter
 *    advances by 3 and the child stream is reseeded from that counter, making
 *    each child deterministic and independent of sibling order.
 *  - leaf-level children use the continuous hierarchy stream instead (no reseed).
 *
 * Numeric fidelity note: x86-64 SSE trig is not fdlibm, so bit-exactness is
 * unattainable in principle; the port targets structural exactness (identical
 * draw order, counts, stream consumption) with closest-possible float math.
 */
public final class SptExactGen {

    /** Gothic's hardcoded hierarchy settings store one leaf orientation group at +0x1c. */
    static final int LEAF_ORIENTATION_GROUPS = 1;

    // ---------- branch initial record (adanos SptBranchInitial, 8 floats) ----------
    // [0] length, [1] azimuth start angle (deg), [2] startAngle curve value,
    // [3] gravity, [4] radius, [5] flexibility, [6] initial radius, [7] radius copy
    static final class Initial {
        final float[] v = new float[8];
    }

    // ---------- section record (adanos SptBranchSection, stride 0x48) ----------
    // frame[9] column-major, dir[3], center[3], distance, radius, flexibility
    public static final class Section {
        public final float[] frame = new float[9];
        public final float[] dir = new float[3];
        public final float[] center = new float[3];
        public float distance;
        public float radius;
        public float flexibility;
    }

    // ---------- hierarchy branch record (adanos stride 0x70, fields we need) ----------
    public static final class Branch {
        public int parent = -1;
        public int level;
        public float length;          // +0x1c equivalent: the length scalar used for child counts
        public float attach;          // attachment fraction on the parent
        public float azimuth;         // prepareBranch output 1, offsets the bark V (15002)
        public float baseRadius;      // prepareBranch output 7, scales relative bark U
        public int seed;              // child stream counter; odd flips the bark twist
        public float x;               // curve-x of this branch
        public boolean frondCarrier;  // level reached the frond level with records present
        public float initialRadius;   // +0x34: prepareSptBranch output 6
        public int frondTexture;      // record index
        public float frondRadius;     // half width of the frond
        public float frondRoll;       // degrees, negated on every other frond branch
        public float frondWeight;     // lambda1 weight: bit-hack arc length x length scalar
        public final List<Section> sections = new ArrayList<>();
    }

    /** One accepted leaf: placement plus the selected type/variant. */
    public static final class Leaf {
        public float shade;    // grey vertex colour, 0..1
        public float[] normal;
        public LeafPlacement placement;
        public int type;       // leaf type index (variant >> 1)
        public int variant;    // pool variant index (2t or 2t+1; even = mirrored card)
        public int orientationIndex; // prepareSptLeafAttributes draw modulo the hardcoded orientation-group count
    }

    public static final class Hierarchy {
        public float treeSize;
        int frondBranches;            // running count, drives the roll sign
        SptExact.Random stream;       // generation stream, left in its post-hierarchy state
        public final List<Branch> branches = new ArrayList<>();
        public int leafLevel = -1;    // level index that carries leaves (adanos hierarchySettings+0x18)
        public int leafCandidates;
        public int leafAccepted;
        public final List<float[]> leafPositions = new ArrayList<>();  // accepted centers (xyz) — the GLOBAL collision list
        public final List<Integer> leafTypes = new ArrayList<>();      // parallel type indices
        public final List<Leaf> leaves = new ArrayList<>();            // full placement records, parallel
    }

    /** adanos::prepareSptGeneration(seed, size, variance): size draw from a copy. */
    static float prepareGeneration(SptExact.Random rng, float size, float variance) {
        SptExact.Random copy = rng.copy();
        float draw = copy.next();
        // hi/lo are float, then the binary interpolates in double and rounds once.
        float lo = size - variance;
        float hi = size + variance;
        return (float) (((double) hi - (double) lo) * (double) draw + (double) lo);
    }

    /**
     * adanos::prepareSptBranch — 7 draws in fixed order, output Initial.
     * Curve slots are the level curve array indexed by tag-6000 order:
     * slot 4 = length (6004), slot 5 = radius (6005), slot 6 = radiusProfile (6006),
     * slot 7 = startAngle (6007), slot 1 = gravity (6001), slot 2 = flexibility (6002).
     *
     * @param x           curve-x of the branch (0 trunk; attachment pos for children)
     * @param scale       length scale (tree size trunk; passed scalar for children)
     * @param parentRadius radius of parent at attachment, negative for the trunk
     */
    static Initial prepareBranch(SptCurve[] curves, float x, float scale, float parentRadius,
                                 SptExact.Random rng) {
        Initial out = new Initial();
        // draw 1: length curve (slot 4) at x, scaled
        float len = SptExact.curve(curves[4], x, rng.next());
        out.v[0] = len * scale;
        // draw 2: azimuth start angle, uniform +/-180 degrees
        out.v[1] = (float) ((double) rng.next() * 360.0 + -180.0);
        // draw 3: startAngle curve (slot 7) at x
        out.v[2] = SptExact.curve(curves[7], x, rng.next());
        // draw 4: gravity curve (slot 1) at x
        out.v[3] = SptExact.curve(curves[1], x, rng.next());
        // draw 5: radius curve (slot 5) at x, scaled — also copied to v[7]
        float radius = SptExact.curve(curves[5], x, rng.next()) * scale;
        out.v[4] = radius;
        out.v[7] = radius;
        // draw 6: flexibility curve (slot 2) at x
        out.v[5] = SptExact.curve(curves[2], x, rng.next());
        // draw 7: radiusProfile curve (slot 6) AT X=0 times radius -> initial radius
        float initialRadius = SptExact.curve(curves[6], 0, rng.next()) * radius;
        // clamp: child base radius may not exceed parentRadius * 0.85
        if (parentRadius > 0.0f && (double) parentRadius * 0.8500000238418579 < (double) initialRadius) {
            initialRadius = (float) ((double) parentRadius * 0.8500000238418579);
            out.v[4] = initialRadius;
        }
        out.v[6] = initialRadius;
        return out;
    }

    /**
     * adanos::sptSectionParameters: spacing table. count+1 entries; entry 0 = 0,
     * entries i=1..count = pow(i/count, exponent) in double precision.
     */
    static float[] sectionParameters(int count, float exponent) {
        float[] table = new float[count + 1];
        table[0] = 0f;
        for (int i = 1; i <= count; i++) {
            table[i] = (float) Math.pow((double) i / (double) count, (double) exponent);
        }
        return table;
    }

    /**
     * adanos::startSptSection — first section of a branch, 5 draws.
     * @param parentFrame  parent branch frame at attachment (identity for trunk)
     * @param parentDir    parent direction at attachment (trunk: up vector)
     * @param position     attachment position in world
     */
    static Section startSection(SptCurve[] curves, Initial init, float[] parentFrame,
                                float[] parentDir, float[] position, SptExact.Random rng) {
        Section out = new Section();
        // draw 1+2: disturbance variation angles at x=0 (curve slot 0)
        float angle1 = SptExact.variation(curves[0], 0, rng.next());
        float angle2 = SptExact.variation(curves[0], 0, rng.next());
        // frame: rotate parent direction into frame space, axis-rotate by azimuth,
        // compose with parent frame, then rotateSptFrame by the two angles.
        SptExact.Mat3 parent = new SptExact.Mat3();
        System.arraycopy(parentFrame, 0, parent.m, 0, 9);
        float[] axis = parent.transform(parentDir, true);
        SptExact.Mat3 azimuth = SptExact.Mat3.axisRotation(init.v[1], axis);
        SptExact.Mat3 composed = SptExact.Mat3.multiply(parent, azimuth);
        SptExact.Mat3 frame = composed.rotateFrame(angle2 + init.v[2], angle1);
        System.arraycopy(frame.m, 0, out.frame, 0, 9);
        // position copied verbatim; distance along branch = 0
        out.center[0] = position[0];
        out.center[1] = position[1];
        out.center[2] = position[2];
        out.distance = 0f;
        // draw 3: radiusProfile curve (slot 6) at x=0 times initial radius
        out.radius = SptExact.curve(curves[6], 0, rng.next()) * init.v[4];
        // draw 4: flexibilityProfile curve (slot 3) at x=0 times initial flexibility
        out.flexibility = SptExact.curve(curves[3], 0, rng.next()) * init.v[5];
        // direction: transform (1,0,0) by the frame, then gravity correction
        float[] base = frame.transform(new float[]{1f, 0f, 0f}, false);
        SptExact.Correction correction = new SptExact.Correction(base);
        // draw 5: gravity-profile curve (slot 8) at x=0; angle remap (v-0.5)*-2.
        // The correction's angle*scale fields multiply the gravity strength
        // (sptDirectionCorrection +0xc/+0x10), NOT the axis components.
        float g = SptExact.curve(curves[8], 0, rng.next());
        float angle = correction.scale * correction.angle * init.v[3]
                * (float) (((double) g + -0.5) * -2.0);
        SptExact.Mat3 tilt = SptExact.Mat3.axisRotation(angle, correction.axis);
        SptExact.Mat3 finalFrame = SptExact.Mat3.multiply(tilt, frame);
        System.arraycopy(finalFrame.m, 0, out.frame, 0, 9);
        float[] dir = finalFrame.transform(new float[]{1f, 0f, 0f}, false);
        out.dir[0] = dir[0];
        out.dir[1] = dir[1];
        out.dir[2] = dir[2];
        return out;
    }

    /**
     * adanos::advanceSptSection — one further section, 5 draws.
     * @param fraction length fraction from the spacing table
     */
    static Section advanceSection(SptCurve[] curves, Initial init, Section prev, float fraction,
                                  SptExact.Random rng) {
        Section out = new Section();
        float step = init.v[0] * fraction - prev.distance;
        // draw 1: radius curve (slot 6) at fraction, times initial radius scalar
        out.radius = SptExact.curve(curves[6], fraction, rng.next()) * init.v[4];
        // draw 2: flexibility profile (slot 3) at fraction
        out.flexibility = SptExact.curve(curves[3], fraction, rng.next()) * init.v[5];
        // gravity tilt about the direction correction of the previous direction
        SptExact.Mat3 prevFrame = new SptExact.Mat3();
        System.arraycopy(prev.frame, 0, prevFrame.m, 0, 9);
        float[] baseDir = prevFrame.transform(new float[]{1f, 0f, 0f}, false);
        SptExact.Correction correction = new SptExact.Correction(baseDir);
        // draw 3: gravity-profile curve (slot 8) at fraction; correction scale*angle
        // fields multiply the strength, exactly as in startSptSection.
        float g = SptExact.curve(curves[8], fraction, rng.next());
        float angle = correction.scale * correction.angle * init.v[3]
                * (float) (((double) g + -0.5) * -2.0);
        SptExact.Mat3 tilt = SptExact.Mat3.axisRotation(angle, correction.axis);
        SptExact.Mat3 composed = SptExact.Mat3.multiply(tilt, prevFrame);
        // draw 4+5: disturbance variation angles at fraction
        float angle1 = SptExact.variation(curves[0], fraction, rng.next());
        float angle2 = SptExact.variation(curves[0], fraction, rng.next());
        SptExact.Mat3 frame = composed.rotateFrame(angle2, angle1);
        System.arraycopy(frame.m, 0, out.frame, 0, 9);
        float[] dir = frame.transform(new float[]{1f, 0f, 0f}, false);
        out.dir[0] = dir[0];
        out.dir[1] = dir[1];
        out.dir[2] = dir[2];
        // integrate position along the PREVIOUS direction by the step length
        out.center[0] = prev.dir[0] * step + prev.center[0];
        out.center[1] = prev.dir[1] * step + prev.center[1];
        out.center[2] = prev.dir[2] * step + prev.center[2];
        out.distance = step + prev.distance;
        return out;
    }

    /** adanos::buildSptSectionChain — spacing table + start + advances. */
    static List<Section> buildSectionChain(SptCurve[] curves, Initial init, int sectionCount,
                                           float spacingExponent, float[] parentFrame,
                                           float[] parentDir, float[] position, SptExact.Random rng) {
        float[] table = sectionParameters(sectionCount, spacingExponent);
        List<Section> sections = new ArrayList<>();
        sections.add(startSection(curves, init, parentFrame, parentDir, position, rng));
        for (int i = 1; i < table.length; i++) {
            sections.add(advanceSection(curves, init, sections.get(sections.size() - 1), table[i], rng));
        }
        return sections;
    }
    // ---------- attachment machinery ----------

    /** adanos::locateSptBranchAttachment — scan sections 1..n-1 for the first whose
     *  cumulative distance strictly exceeds the target; attachment is in the segment
     *  before it. When the scan completes without a hit the binary falls back to
     *  segment 0 (lVar6 reset), extrapolating the fraction — NOT the last segment. */
    static int locateAttachment(List<Section> sections, float targetDist, float[] fractionOut) {
        int last = sections.size() - 1;
        int seg = 0;
        for (int i = 1; i < sections.size(); i++) {
            if (targetDist < sections.get(i).distance) {
                seg = i - 1;
                break;
            }
        }
        float d0 = sections.get(seg).distance;
        float d1 = sections.get(Math.min(seg + 1, last)).distance;
        float span = d1 - d0;
        if (span == 0f) throw new IllegalStateException("Degenerate SPT attachment segment");
        fractionOut[0] = (targetDist - d0) / span;
        return seg;
    }

    /** adanos::interpolateSptBranchPosition — componentwise lerp; note z uses the
     *  factored order param_4 * (c - a) + a while x/y use (c - a) * param_4 + a. */
    static float[] interpolatePosition(float[] a, float[] b, float f) {
        return new float[] {
            (b[0] - a[0]) * f + a[0],
            (b[1] - a[1]) * f + a[1],
            f * (b[2] - a[2]) + a[2],
        };
    }

    /**
     * adanos::sptChildCount — trunc(scale * frequency / divisor), clamped >= 0.
     * At the call sites divisor = tree size scalar, scale = parent branch length.
     */
    static int childCount(float frequency, float treeSize, float parentLength) {
        double n = Math.floor((double) parentLength * ((double) frequency / (double) treeSize));
        return (int) Math.max(0.0, n);
    }

    /**
     * adanos::sampleSptChild — attachment fraction + child length.
     * Branch mode: the shared counter advances by 3 and the child stream is
     * reseeded from it — each child's noise is independent of sibling order.
     * Leaf mode: no reseed, the continuous hierarchy stream is used.
     *
     * @param firstChild child index == 0 compresses the attachment range to
     *                   lerp(lo,hi,0.85)..lerp(lo,hi,0.95) (the leader branch)
     * @return {attachFraction, length, normalizedPosition}
     */
    static float[] sampleChild(float lo, float hi, float parentLength, int childIndex,
                               boolean leafMode, int[] counter, SptExact.Random rng) {
        float effLo = lo, effHi = hi;
        int c = counter[0];
        if (!leafMode) {
            c = c + 3;
            // attachment draw uses a stream seeded with the advanced counter
            SptExact.Random attachStream = new SptExact.Random(c);
            if (childIndex == 0) {
                effLo = (float) ((hi - lo) * 0.8500000238418579 + lo);
                effHi = (float) ((hi - lo) * 0.949999988079071 + lo);
            }
            float draw = attachStream.next();
            float attach = (effHi - effLo) * draw + effLo;
            float normalized = (attach - lo) / (hi - lo);
            // child stream: reseed with the same counter, consume exactly one
            SptExact.Random childStream = new SptExact.Random(c);
            childStream.next();
            rng.copyFrom(childStream);
            counter[0] = c;
            return new float[] {attach, parentLength * attach, normalized};
        }
        float draw = rng.next();
        float attach = (effHi - effLo) * draw + effLo;
        float normalized = (attach - lo) / (hi - lo);
        counter[0] = c;
        return new float[] {attach, parentLength * attach, normalized};
    }

    static float leafDim(float relative, float absolute, float nominalSize) {
        return nominalSize > 0 && relative != 0 ? relative * nominalSize : absolute;
    }

    // ---------- leaf pipeline (adanos placeSptLeaf/selectSptLeaf/acceptance) ----------

    /** The adanos placeSptLeaf output record: offset length, spin angle, the
     *  composed orientation frame, the offset direction, and the final position. */
    public static final class LeafPlacement {
        public float offsetLen;
        public float spinDeg;
        public final float[] frame = new float[9];
        public final float[] dir = new float[3];
        public final float[] pos = new float[3];
    }

    /** Leaf tilt angle: hierarchySettings+0x24, written as the hardcoded constant
     *  60.0 in buildSptGothicTree; no .spt tag decodes into that field. */
    static final float LEAF_TILT_DEGREES = 60f;

    /**
     * adanos::placeSptLeaf — exactly 2 draws per leaf candidate, exact frame composition:
     *  1. leaf length curve (slot 4 of the leaf level curves) at curve-x;
     *     offsetLen = (nominalTreeSize * curveValue) / (float) leafLevelSegments
     *     (divisor = tag 6009 section count of the leaf level, level data +0x8e0c)
     *  2. spinDeg = draw * 360.0 - 180.0 (double math, constants verified in .rdata)
     * Frame composition (verified against the decompilation):
     *   axis  = parentFrame^T * sectionDir        (frame-space branch axis)
     *   M1    = parentFrame * axisRotation(spinDeg, axis)
     *   M2    = M1 * axisRotation(60.0, (0,1,0))  (tilt about frame-local Y)
     *   dir   = M2 * (1,1,0)                      (constant base vector, .rdata verified)
     *   pos   = attachPos + dir * offsetLen
     */
    static LeafPlacement placeLeaf(SptCurve leafLengthCurve, float x, float nominalSize,
                                   int leafLevelSegments, float[] attachPos, float[] sectionFrame,
                                   float[] sectionDir, SptExact.Random rng) {
        LeafPlacement out = new LeafPlacement();
        float curveVal = SptExact.curve(leafLengthCurve, x, rng.next());
        out.offsetLen = (nominalSize * curveVal) / (float) leafLevelSegments;
        double spin = (double) rng.next() * 360.0 + -180.0;
        out.spinDeg = (float) spin;
        SptExact.Mat3 parent = new SptExact.Mat3();
        System.arraycopy(sectionFrame, 0, parent.m, 0, 9);
        float[] axis = parent.transform(sectionDir, true);
        SptExact.Mat3 spinRot = SptExact.Mat3.axisRotation((float) spin, axis);
        SptExact.Mat3 m1 = SptExact.Mat3.multiply(parent, spinRot);
        SptExact.Mat3 tiltRot = SptExact.Mat3.axisRotation(LEAF_TILT_DEGREES, new float[] {0f, 1f, 0f});
        SptExact.Mat3 m2 = SptExact.Mat3.multiply(m1, tiltRot);
        System.arraycopy(m2.m, 0, out.frame, 0, 9);
        // oracle-validated: base vector is the frame-local out direction (1,0,0).
        // the earlier (1,1,0) reading of the .rdata constant pair was wrong —
        // with (1,0,0) the DougFir leaf count is exactly 270/270 and positions
        // match the oracle within ~4cm (residual = card pivot vs center offset).
        float[] dir = m2.transform(new float[] {1f, 0f, 0f}, false);
        out.dir[0] = dir[0]; out.dir[1] = dir[1]; out.dir[2] = dir[2];
        out.pos[0] = dir[0] * out.offsetLen + attachPos[0];
        out.pos[1] = dir[1] * out.offsetLen + attachPos[1];
        out.pos[2] = dir[2] * out.offsetLen + attachPos[2];
        return out;
    }

    /**
     * adanos::selectSptLeaf — type selection with the exact conditional draw contract:
     * the alternate-pool coin flip is drawn ONLY when x exceeds the threshold and the
     * alternate pool is non-empty; the index draw only when the chosen pool has >1 entry.
     * Index = floor(scale * draw) % count, scale 1e6 primary / 1e5 alternate (.rdata verified).
     * Returns type index or -1.
     */
    static int selectLeafType(List<Integer> primary, List<Integer> alternate, float x,
                              float threshold, float probability, SptExact.Random rng) {
        List<Integer> pool = primary;
        double scale = 1000000.0;
        if (threshold < x && !alternate.isEmpty()) {
            if (rng.next() <= probability) {
                pool = alternate;
                scale = 100000.0;
            }
        }
        if (pool.isEmpty()) return -1;
        if (pool.size() <= 1) return pool.get(0);
        // The binary rounds the scaled product to float before truncating it.
        int idx = (int) (float) (scale * (double) rng.next());
        if (idx >= pool.size()) idx %= pool.size();
        return pool.get(idx);
    }

    /**
     * adanos::acceptSptLeafPosition — pure axis-aligned cube overlap.
     * r = max(typeWidth, typeHeight) * spacing; reject iff any accepted center
     * overlaps the candidate within r on ALL THREE axes. No Euclidean distance.
     * collisionMode 0 disables rejection entirely.
     */
    static boolean acceptLeaf(List<float[]> accepted, float[] pos, float width, float height,
                              float spacing, int collisionMode) {
        if (collisionMode != 1 && collisionMode != 2) return true;
        float r = Math.max(width, height) * spacing;
        if (r <= 0f) return true;
        for (float[] c : accepted) {
            if (pos[0] < c[0] + r && c[0] - r < pos[0]
                    && pos[1] < c[1] + r && c[1] - r < pos[1]
                    && pos[2] < c[2] + r && c[2] - r < pos[2]) {
                return false;
            }
        }
        return true;
    }

    // ---------- recursion driver ----------

    /**
     * adanos::buildSptHierarchy + recursion lambda $_0, transliterated.
     *
     * Stream/discipline facts reproduced here:
     *  - one hierarchy stream per tree; branch children reseed per-child from the
     *    frame-local counter (+3 per child), leaves draw from the continuous stream.
     *  - the counter is FRAME-LOCAL: each recursion frame starts from the counter
     *    value its parent had after sampling that child; descendants do not write
     *    back (literal reading of the decompilation — sibling seed ranges can
     *    overlap, and that is reproduced faithfully).
     *  - recursion is depth-first, interleaved with sibling creation.
     */
    public static Hierarchy buildHierarchy(SptDefinition def, long seed) {
        Hierarchy out = new Hierarchy();
        // curve slots 0..8: 6000 disturbance, 6001 gravity, 6002 flexibility,
        // 6003 flexibilityProfile, 6004 length, 6005 radius, 6006 radiusProfile,
        // 6007 startAngle, 6017 gravityProfile at slot 8.
        int levelCount = def.levels.size();
        SptCurve[][] curves = new SptCurve[levelCount][];
        for (int i = 0; i < levelCount; i++) {
            SptDefinition.BranchLevel lvl = def.levels.get(i);
            curves[i] = new SptCurve[] {
                lvl.disturbance, lvl.gravity, lvl.flexibility, lvl.flexibilityProfile,
                lvl.length, lvl.radius, lvl.radiusProfile, lvl.startAngle, lvl.gravityProfile
            };
        }
        out.leafLevel = -1;
        for (int i = 0; i < levelCount; i++) {
            if (def.levels.get(i).leafLevel) { out.leafLevel = i; break; }
        }

        SptExact.Random stream = new SptExact.Random((int) seed);
        out.treeSize = prepareGeneration(stream, def.size, def.sizeVariance);

        // trunk: prepareBranch(x=0, scale=treeSize, parentRadius=-1), then the
        // section chain at the origin with identity frame and +z base direction.
        Initial init = prepareBranch(curves[0], 0f, out.treeSize, -1f, stream);
        Branch trunk = new Branch();
        trunk.level = 0;
        trunk.parent = -1;
        trunk.length = init.v[0];
        trunk.initialRadius = init.v[6];
        out.stream = stream;
        trunk.x = 0f;
        trunk.azimuth = init.v[1];
        trunk.baseRadius = init.v[7];
        trunk.seed = (int) seed;
        trunk.attach = 0f;
        float[] identity = new float[] {1, 0, 0, 0, 1, 0, 0, 0, 1};
        float[] up = new float[] {0, 0, 1};
        float[] origin = new float[] {0, 0, 0};
        trunk.sections.addAll(buildSectionChain(curves[0], init,
                Math.max(1, def.levels.get(0).segments), def.levels.get(0).sectionSpacing,
                identity, up, origin, stream));
        out.branches.add(trunk);
        // lambda1 runs for the trunk too (no-op unless the frond level is 0)
        frondPostprocess(out, def, trunk, stream);

        // recursion: children of the trunk, counter seeded with the tree seed.
        recurse(out, def, curves, 0, new int[] {(int) seed}, stream);
        return out;
    }

    /** The recursion lambda $_0: spawn the children of one branch, depth-first. */
    private static void recurse(Hierarchy tree, SptDefinition def, SptCurve[][] curves,
                                int parentIndex, int[] counterInit, SptExact.Random stream) {
        Branch parent = tree.branches.get(parentIndex);
        int level = parent.level;
        int levelCount = def.levels.size();
        if (level + 1 >= levelCount) return;
        SptDefinition.BranchLevel childLevel = def.levels.get(level + 1);
        if (childLevel.children == null) return;
        float frequency = childLevel.children.count();
        int count = childCount(frequency, tree.treeSize, parent.length);
        if (count <= 0) return;
        int[] counter = new int[] {counterInit[0]};
        float lo = childLevel.children.first();
        float hi = childLevel.children.last();
        boolean leafChildren = childLevel.leafLevel;
        // lambda1 frond postprocess: 2 draws per branch at/above the frond level
        // (record pick + angle lerp), only when the document has frond texture records.
        int leafLevelSegments = tree.leafLevel >= 0 ? Math.max(1, def.levels.get(tree.leafLevel).segments) : 1;
        // collision mode 1 tests against positions accepted on THIS parent branch
        // only; the list is constructed once per recursion frame (per parent branch).
        List<float[]> branchAccepted = new ArrayList<>();
        // type pools hold variant indices: two entries per type (2t authored,
        // 2t+1 mirrored), bucketed by the type's alternate flag.
        List<Integer> primary = new ArrayList<>();
        List<Integer> alternate = new ArrayList<>();
        for (int t = 0; t < def.leafMaps.size(); t++) {
            List<Integer> pool = def.leafMaps.get(t).alternate ? alternate : primary;
            pool.add(2 * t);
            pool.add(2 * t + 1);
        }
        for (int i = 0; i < count; i++) {
            if (!leafChildren) {
                // branch child: sample attachment, locate on parent, inherit radius,
                // prepare + build its section chain — adanos::buildSptChildBranch.
                float[] sampled = sampleChild(lo, hi, parent.length, i, false, counter, stream);
                float attachDist = sampled[0];
                // sampleChild output[1] is the distance along the parent in branch units;
                // output[2] is the normalized attachment position = curve-x.
                float targetDist = sampled[1];
                float[] frac = new float[1];
                int seg = locateAttachment(parent.sections, targetDist, frac);
                Section s0 = parent.sections.get(seg);
                Section s1 = parent.sections.get(Math.min(seg + 1, parent.sections.size() - 1));
                float[] pos = interpolatePosition(s0.center, s1.center, frac[0]);
                float parentRadius = (s1.radius - s0.radius) * frac[0] + s0.radius;
                Initial childInit = prepareBranch(curves[level + 1], sampled[2], tree.treeSize,
                        parentRadius, stream);
                Branch child = new Branch();
                child.level = level + 1;
                child.parent = parentIndex;
                child.attach = attachDist;
                child.x = sampled[2];
                child.azimuth = childInit.v[1];
                child.baseRadius = childInit.v[7];
                child.seed = counter[0];
                child.length = childInit.v[0];
                child.initialRadius = childInit.v[6];
                child.sections.addAll(buildSectionChain(curves[level + 1], childInit,
                        Math.max(1, childLevel.segments), childLevel.sectionSpacing,
                        s0.frame, s0.dir, pos, stream));
                tree.branches.add(child);
                int childIndex2 = tree.branches.size() - 1;
                frondPostprocess(tree, def, child, stream);
                recurse(tree, def, curves, childIndex2, counter, stream);
            } else {
                // leaf children: adanos leaf pipeline — sampleChild (1 draw),
                // placeSptLeaf (2 draws), selectSptLeaf (0-2 conditional draws),
                // cube acceptance, then 2 draws (attributes + color) per ACCEPTED leaf.
                float[] sampled = sampleChild(lo, hi, parent.length, i, true, counter, stream);
                tree.leafCandidates++;
                float targetDist = sampled[1];
                float[] frac = new float[1];
                int seg = locateAttachment(parent.sections, targetDist, frac);
                Section s0 = parent.sections.get(seg);
                Section s1 = parent.sections.get(Math.min(seg + 1, parent.sections.size() - 1));
                float[] pos = interpolatePosition(s0.center, s1.center, frac[0]);
                SptCurve leafLen = tree.leafLevel >= 0 && curves[tree.leafLevel] != null
                        ? curves[tree.leafLevel][4] : null;
                // placeSptLeaf's scale is the GENERATED size (hierarchy+0), unlike
                // the type dimensions which scale with the nominal size.
                LeafPlacement placement = placeLeaf(leafLen, sampled[2], tree.treeSize,
                        leafLevelSegments, pos, s0.frame, s0.dir, stream);
                // type selection x: the leaf's own normalized position, EXCEPT when
                // tag 3001 (orientationGroups) is zero — then the parent branch's
                // curve-x (the first ancestor attachment scalar) is used instead.
                float selX = def.leafSettings.orientationGroups == 0 ? parent.x : sampled[2];
                int variant = selectLeafType(primary, alternate, selX,
                        def.leafSettings.alternateThreshold, def.leafSettings.alternateProbability, stream);
                if (variant < 0) continue;
                int type = variant >> 1;
                SptDefinition.LeafMap map = def.leafMaps.get(type);
                // acceptance dims use the NOMINAL size (tag 2006), not the generated scalar
                float w = leafDim(map.relativeWidth, map.absoluteWidth, def.size);
                float h = leafDim(map.relativeHeight, map.absoluteHeight, def.size);
                int mode = def.leafSettings.collisionMode;
                List<float[]> tested = mode == 1 ? branchAccepted : tree.leafPositions;
                if (acceptLeaf(tested, placement.pos, w, h, def.leafSettings.spacing, mode)) {
                    tree.leafAccepted++;
                    // finishSptLeafRecord: prepareSptLeafAttributes + sampleSptLeafColor,
                    // exactly one draw each, consumed before the next sibling.
                    float orientationDraw = stream.next();
                    float colorDraw = stream.next();
                    tree.leafPositions.add(placement.pos);
                    if (mode == 1) branchAccepted.add(placement.pos);
                    tree.leafTypes.add(type);
                    Leaf leaf = new Leaf();
                    leaf.placement = placement;
                    leaf.type = type;
                    leaf.variant = variant;
                    leaf.orientationIndex = (int) (orientationDraw * 10000f) % LEAF_ORIENTATION_GROUPS;
                    shadeLeaf(leaf, def.leafSettings, map, tree, parent, sampled[2], pos, colorDraw);
                    tree.leaves.add(leaf);
                }
            }
        }
    }

    /**
     * adanos::finishSptLeafRecord: lighting normal and vertex colour, both
     * oracle-exact. Tag 3001 counts the ancestors taken into account: the normal
     * blends the direction from the attachment point with the direction from the
     * base of the branch that many levels up, and with tag 3009 set the leaf
     * position is multiplied by those branches' own positions before inner
     * leaves are tipped down and darkened by the 3010 strength.
     */
    private static void shadeLeaf(Leaf leaf, SptDefinition.LeafSettings settings, SptDefinition.LeafMap map,
                                  Hierarchy tree, Branch parent, float x, float[] attach, float colorDraw) {
        List<Branch> chain = new ArrayList<>();
        for (Branch b = parent; b != null; b = b.parent < 0 ? null : tree.branches.get(b.parent)) chain.add(b);
        int ancestors = settings.orientationGroups;
        float depth = x;
        if (settings.rotateUpward) {
            for (int i = 0; i < Math.min(ancestors, chain.size()); i++) depth *= chain.get(i).x;
        }
        float[] base = chain.get(ancestors < chain.size() ? ancestors : 0).sections.get(0).center;
        float[] near = direction(attach, leaf.placement.pos), far = direction(base, leaf.placement.pos);
        float[] n = new float[3];
        for (int k = 0; k < 3; k++) n[k] = far[k] + (near[k] - far[k]) * map.colorVariance;
        n = direction(new float[3], n);
        if (settings.rotateUpward) n[2] += settings.upward * (1f - depth) * -2f;
        leaf.normal = direction(new float[3], n);
        float dim = settings.rotateUpward ? (1f - settings.upward) * (1f - depth) + depth : 1f;
        float color = map.colorR + (colorDraw * 2f - 1f) * map.colorVariance;
        float grey = color * ((int) (dim * 255f) / 255f);
        leaf.shade = (int) (Math.max(0f, Math.min(1f, grey)) * 255f) / 255f;
    }

    private static float[] direction(float[] from, float[] to) {
        float x = to[0] - from[0], y = to[1] - from[1], z = to[2] - from[2];
        float len = (float) Math.sqrt(x * x + y * y + z * z);
        return len > 0f ? new float[] {x / len, y / len, z / len} : new float[] {x, y, z};
    }

    /**
     * lambda1 frond postprocess: for every branch whose level reaches the frond
     * level (hierarchySettings+0x48 <= level) with fronds present in the document
     * (byte +0x22), the frond record selection consumes 2 draws — first the record
     * index pick, then the angle lerp — but only when frond texture records exist.
     * The branch weight is the section-chain arc length accumulated with the
     * binary's bit-hack square root, times the initial radius (branch+0x34).
     */
    private static void frondPostprocess(Hierarchy tree, SptDefinition def, Branch branch, SptExact.Random stream) {
        if (!def.fronds.enabled || def.fronds.level < 0 || branch.level < def.fronds.level) return;
        float weight = 0f;
        List<Section> sections = branch.sections;
        if (sections.size() > 1) {
            float px = sections.get(0).center[0];
            float py = sections.get(0).center[1];
            float pz = sections.get(0).center[2];
            for (int i = 1; i < sections.size(); i++) {
                float cx = sections.get(i).center[0];
                float cy = sections.get(i).center[1];
                float cz = sections.get(i).center[2];
                float dx = cx - px, dy = cy - py, dz = cz - pz;
                int bits = Float.floatToRawIntBits(dz * dz + dx * dx + dy * dy);
                weight += Float.intBitsToFloat((bits >>> 1) + 0x1fc00000);
                px = cx; py = cy; pz = cz;
            }
        }
        int count = def.fronds.textures.size();
        tree.frondBranches++;
        if (count > 0) {
            int pick = (int) Math.rint(stream.next() * 100000f) % count;
            SptDefinition.FrondTexture t = def.fronds.textures.get(pick);
            float roll = (t.maxAngle - t.minAngle) * stream.next() + t.minAngle;
            branch.frondTexture = pick;
            branch.frondRadius = t.aspect * weight * 0.5f * t.scale;
            branch.frondRoll = (tree.frondBranches & 1) != 0 ? -roll : roll;
        }
        branch.frondCarrier = true;
        branch.frondWeight = weight * branch.initialRadius;
    }
}
