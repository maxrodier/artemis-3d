package ca.artemis.game.world.speedtree;

import ca.artemis.game.world.speedtree.SptMath.Quat;
import ca.artemis.game.world.speedtree.SptMath.Vec3;
import ca.artemis.game.world.speedtree.SptRandom.Stream;
import ca.artemis.game.world.speedtree.SptRandom.Use;

import java.util.ArrayList;
import java.util.List;

/**
 * Procedural tree generation from a parsed .spt definition. Port of the
 * ByroRedux generator, which implements the reverse-engineered SpeedTreeRT-era
 * architecture: recursive branch levels swept along splines shaped by
 * disturbance/gravity curves, bark tubes with trunk flare, leaf cards and
 * frond ribbons placed by golden-angle distribution.
 *
 * Readings/choices (not yet verified against the original engine — see
 * docs/TREES.md): curve headers are Range (a + (b-a)*shape + c*spread),
 * children count is a level total shared among parents by length, gravity
 * pulls up at 45 degrees per unit, disturbance 1 degree per unit, azimuth
 * jitter 20 degrees, curve positions read in-range.
 */
public final class TreeGenerator {

    /** The golden angle: successive children turn by it around their parent. */
    private static final float GOLDEN_ANGLE = 2.3999631f;
    private static final float TAU = (float) (Math.PI * 2);

    // generation constants (choices, tunable — see docs/TREES.md)
    private float worldScale = 1f;
    private float gravityDegrees = 45f;
    private float disturbanceDegrees = 1f;
    private float azimuthJitterDegrees = 20f;

    /** One branch: a spine of equal segments with a radius at each joint. */
    static final class Branch {
        int level;
        int parent = -1;
        float attach;
        float attachX;
        float[] attachPointZup = new float[3];
        float length;
        int sides;
        final List<Vec3> spine = new ArrayList<>();
        final List<Float> radii = new ArrayList<>();
        final List<Vec3> across = new ArrayList<>();
        final List<ExactSection> exactSections = new ArrayList<>();
        Stream stream;

        int segments() { return spine.size() - 1; }

        Vec3 direction(int i) {
            return spine.get(i + 1).sub(spine.get(i)).normalizeOr(Vec3.Y);
        }

        /** The segment holding point s (0..1) along the branch, and how far through it. */
        int[] segmentAt(float s, float[] throughOut) {
            float along = Math.max(0, Math.min(1, s)) * segments();
            int i = Math.min((int) along, segments() - 1);
            throughOut[0] = along - i;
            return new int[]{i};
        }
    }

    /** The generated mesh: positions/normals/uvs/indices per material group. */
    public static final class Mesh {
        public final List<float[]> positions = new ArrayList<>();
        public final List<float[]> normals = new ArrayList<>();
        public final List<float[]> uvs = new ArrayList<>();
        /** Leaf-card centers; for ordinary geometry this repeats the position. */
        public final List<float[]> centers = new ArrayList<>();
        /** Per-vertex diffuse shade in the original vertex-color sense. */
        public final List<Float> shades = new ArrayList<>();
        public final List<Integer> indices = new ArrayList<>();

        int push(Vec3 pos, Vec3 normal, float u, float v) {
            return pushCentered(pos, pos, normal, u, v, 1f);
        }

        int pushCentered(Vec3 pos, Vec3 center, Vec3 normal, float u, float v) {
            return pushCentered(pos, center, normal, u, v, 1f);
        }

        int pushCentered(Vec3 pos, Vec3 center, Vec3 normal, float u, float v, float shade) {
            positions.add(pos.array());
            centers.add(center.array());
            normals.add(normal.array());
            uvs.add(new float[]{u, v});
            shades.add(shade);
            return positions.size() - 1;
        }
    }

    /** The full generation result: bark mesh, leaf cards, frond ribbons. */
    public static final class Tree {
        public final Mesh bark = new Mesh();
        public final Mesh leaves = new Mesh();
        public final Mesh fronds = new Mesh();
        public float unit;
    }

    /** The curve's value at x: header a b c reads as a + (b-a)*shape(x) + c*spread. */
    private float curveValue(SptCurve curve, float x, float spread) {
        if (curve == null) return 0;
        float a = curve.header[0], b = curve.header[1], c = curve.header[2];
        return a + (b - a) * curve.evaluate(x) + c * spread;
    }

    /** Sweep one branch along its spine: gravity/disturbance turns per segment. */
    private Branch sweep(SptDefinition.BranchLevel settings, int level, int parent, float attach,
                         float x, Vec3 origin, Vec3 direction, Vec3 across0, float length, float radius, Stream stream) {
        int sides = Math.max(3, settings.ringSides);
        int segments = Math.max(1, settings.segments);
        Branch branch = new Branch();
        branch.level = level;
        branch.parent = parent;
        branch.attach = attach;
        branch.length = length;
        branch.sides = sides;
        branch.stream = stream;

        float gravity = curveValue(settings.gravity, x, stream.signed(Use.GRAVITY, 0));
        float turns = Math.max(1, segments - 1);
        float step = length / segments;
        Vec3 heading = direction;
        Vec3 across = across0;
        branch.spine.add(origin);
        for (int i = 0; i < segments; i++) {
            if (i > 0) {
                float s = i / (float) segments;
                // gravity turns toward world up or down, and not past it
                float lift = gravity * (settings.gravityProfile != null ? settings.gravityProfile.evaluate(s) : 0);
                float angle = lift * (float) Math.toRadians(gravityDegrees) / turns;
                boolean upward = angle >= 0;
                Vec3 target = upward ? Vec3.Y : Vec3.Y.mul(-1);
                float room = heading.angleBetween(target);
                if (angle != 0 && room > 1e-6f) {
                    Vec3 axis = heading.cross(target).normalizeOr(across);
                    Quat turn = Quat.fromAxisAngle(axis, Math.min(Math.abs(angle), room));
                    heading = turn.rotate(heading);
                    across = turn.rotate(across);
                }
                // disturbance turns by its value toward a random side
                float spread = stream.signed(Use.DISTURBANCE_SIZE, i);
                float size = Math.abs(curveValue(settings.disturbance, x, spread));
                float dangle = size * (float) Math.toRadians(disturbanceDegrees) / (float) Math.sqrt(turns);
                if (dangle != 0) {
                    float side = stream.unit(Use.DISTURBANCE_DIRECTION, i) * TAU;
                    Vec3 axis = across.mul((float) Math.cos(side)).add(heading.cross(across).mul((float) Math.sin(side)));
                    Quat turn = Quat.fromAxisAngle(axis.normalizeOr(across), dangle);
                    heading = turn.rotate(heading);
                    across = turn.rotate(across);
                }
                heading = heading.normalizeOr(direction);
                across = across.sub(heading.mul(across.dot(heading))).normalizeOr(heading.anyOrthonormal());
            }
            branch.across.add(across);
            branch.spine.add(branch.spine.get(branch.spine.size() - 1).add(heading.mul(step)));
        }
        for (int i = 0; i <= segments; i++) {
            float s = i / (float) segments;
            float profile = settings.radiusProfile != null ? settings.radiusProfile.evaluate(s) : 1;
            branch.radii.add(radius * Math.max(0, profile));
        }
        return branch;
    }

    /** Split total children among parents in proportion to lengths. */
    static int[] apportion(int total, float[] lengths) {
        double sum = 0;
        for (float l : lengths) sum += l;
        int[] out = new int[lengths.length];
        if (!(sum > 0) || !Double.isFinite(sum)) return out;
        double covered = 0;
        int given = 0;
        for (int i = 0; i < lengths.length; i++) {
            covered += lengths[i];
            int upto = (int) Math.round(total * (covered / sum));
            out[i] = upto - given;
            given = upto;
        }
        return out;
    }

    /** One exact Adanos branch section in the generator's z-up frame. */
    private static final class ExactSection {
        SptExact.Mat3 frame = SptExact.Mat3.identity();
        float[] direction = new float[3];
        float[] center = new float[3];
        float distance;
        float radius;
        float flexibility;
    }

    private static final class ExactInitial {
        float length, azimuth, startAngle, gravity, radius, flexibility, initialRadius;
    }

    /** Mutable exact hierarchy state. Adanos uses one hierarchy stream whose
     * state is reseeded for branch children but left continuous for leaves. */
    private static final class HierarchyState {
        final SptExact.Random random;
        int counter;
        final List<float[]> acceptedLeafCenters = new ArrayList<>();
        final List<Integer> primaryCards = new ArrayList<>();
        final List<Integer> alternateCards = new ArrayList<>();

        HierarchyState(SptExact.Random random, int seed) {
            this.random = random;
            this.counter = seed;
        }
    }

    private static final class ExactLeaf {
        Vec3 center;
        float spread;
        float width, height;
        boolean mirrored;
        float shade = 1f;
        SptDefinition.LeafMap map;
    }

    private static final class Skeleton {
        final List<Branch> branches = new ArrayList<>();
        final List<ExactLeaf> leaves = new ArrayList<>();
        float unit;
    }

    private static Vec3 zupToYup(float[] v) {
        return new Vec3(v[0], v[2], v[1]);
    }

    private static float[] lerp3(float[] a, float[] b, float t) {
        return new float[] {
            a[0] + (b[0] - a[0]) * t,
            a[1] + (b[1] - a[1]) * t,
            a[2] + (b[2] - a[2]) * t
        };
    }

    /** prepareSptBranch: all seven randomized initial branch values in original order. */
    private ExactInitial prepareInitial(SptDefinition.BranchLevel settings, float x, float generatedSize,
                                        float parentRadius, SptExact.Random random) {
        ExactInitial out = new ExactInitial();
        out.length = SptExact.curve(settings.length, x, random.next()) * generatedSize;
        out.azimuth = random.next() * 360f - 180f;
        out.startAngle = SptExact.curve(settings.startAngle, x, random.next());
        out.gravity = SptExact.curve(settings.gravity, x, random.next());
        out.radius = SptExact.curve(settings.radius, x, random.next()) * generatedSize;
        out.flexibility = SptExact.curve(settings.flexibility, x, random.next());
        out.initialRadius = SptExact.curve(settings.radiusProfile, 0, random.next()) * out.radius;
        if (parentRadius > 0 && parentRadius * 0.85f < out.initialRadius) {
            out.initialRadius = parentRadius * 0.85f;
            out.radius = out.initialRadius;
        }
        return out;
    }

    /** startSptSection, including its exact random consumption and matrix order. */
    private ExactSection startSection(SptDefinition.BranchLevel settings, ExactInitial initial,
                                      SptExact.Mat3 parentFrame, float[] parentDirection, float[] center,
                                      SptExact.Random random) {
        float firstDisturbance = SptExact.variation(settings.disturbance, 0, random.next());
        float secondDisturbance = SptExact.variation(settings.disturbance, 0, random.next());
        float[] transformedParentDirection = parentFrame.transform(parentDirection, true);
        SptExact.Mat3 frame = SptExact.Mat3.multiply(parentFrame,
                SptExact.Mat3.axisRotation(initial.azimuth, transformedParentDirection));
        frame = frame.rotateFrame(initial.startAngle + secondDisturbance, firstDisturbance);

        ExactSection out = new ExactSection();
        out.center = center.clone();
        out.distance = 0;
        out.radius = SptExact.curve(settings.radiusProfile, 0, random.next()) * initial.radius;
        out.flexibility = SptExact.curve(settings.flexibilityProfile, 0, random.next()) * initial.flexibility;
        float[] direction = frame.transform(new float[]{1, 0, 0}, false);
        SptExact.Correction correction = new SptExact.Correction(direction);
        float gravityShape = SptExact.curve(settings.gravityProfile, 0, random.next());
        float gravityAngle = correction.scale * correction.angle * initial.gravity * (1f - 2f * gravityShape);
        out.frame = SptExact.Mat3.multiply(SptExact.Mat3.axisRotation(gravityAngle, correction.axis), frame);
        out.direction = out.frame.transform(new float[]{1, 0, 0}, false);
        return out;
    }

    /** advanceSptSection. Position integration intentionally uses the previous direction. */
    private ExactSection advanceSection(SptDefinition.BranchLevel settings, ExactInitial initial,
                                        ExactSection previous, float x, SptExact.Random random) {
        float step = initial.length * x - previous.distance;
        ExactSection out = new ExactSection();
        out.radius = SptExact.curve(settings.radiusProfile, x, random.next()) * initial.radius;
        out.flexibility = SptExact.curve(settings.flexibilityProfile, x, random.next()) * initial.flexibility;

        SptExact.Correction correction = new SptExact.Correction(previous.direction);
        float gravityShape = SptExact.curve(settings.gravityProfile, x, random.next());
        float gravityAngle = correction.scale * correction.angle * initial.gravity * (1f - 2f * gravityShape);
        SptExact.Mat3 frame = SptExact.Mat3.multiply(
                SptExact.Mat3.axisRotation(gravityAngle, correction.axis), previous.frame);
        float firstDisturbance = SptExact.variation(settings.disturbance, x, random.next());
        float secondDisturbance = SptExact.variation(settings.disturbance, x, random.next());
        out.frame = frame.rotateFrame(secondDisturbance, firstDisturbance);
        out.direction = out.frame.transform(new float[]{1, 0, 0}, false);
        out.center = new float[] {
            previous.center[0] + previous.direction[0] * step,
            previous.center[1] + previous.direction[1] * step,
            previous.center[2] + previous.direction[2] * step
        };
        out.distance = previous.distance + step;
        return out;
    }

    /** buildSptSectionChain with the level's spacing exponent. */
    private List<ExactSection> buildChain(SptDefinition.BranchLevel settings, ExactInitial initial,
                                          SptExact.Mat3 parentFrame, float[] parentDirection, float[] center,
                                          SptExact.Random random) {
        int segments = Math.max(1, settings.segments);
        List<ExactSection> sections = new ArrayList<>(segments + 1);
        sections.add(startSection(settings, initial, parentFrame, parentDirection, center, random));
        for (int i = 1; i <= segments; i++) {
            float x = (float) Math.pow(i / (double) segments, settings.sectionSpacing);
            sections.add(advanceSection(settings, initial, sections.get(i - 1), x, random));
        }
        return sections;
    }

    /** Exact Adanos placeSptLeaf: rotate around the parent direction by a random azimuth,
     * tilt by the hierarchy leaf angle, then displace along the frame's (1,1,0) direction. */
    private Vec3 placeExactLeaf(ExactSection section, float[] center, float x, float generatedSize,
                                int divisor, SptCurve distanceCurve, float curveRandom, float azimuthRandom) {
        float curve = SptExact.curve(distanceCurve, x, curveRandom);
        float spread = generatedSize * curve / Math.max(1, divisor);
        float azimuth = azimuthRandom * 360f - 180f;
        float[] localAxis = section.frame.transform(section.direction, true);
        SptExact.Mat3 frame = SptExact.Mat3.multiply(section.frame,
                SptExact.Mat3.axisRotation(azimuth, localAxis));
        frame = SptExact.Mat3.multiply(frame,
                SptExact.Mat3.axisRotation(60f, new float[]{0, 1, 0}));
        float[] outward = frame.transform(new float[]{1, 1, 0}, false);
        return zupToYup(new float[] {
            center[0] + outward[0] * spread,
            center[1] + outward[1] * spread,
            center[2] + outward[2] * spread
        });
    }

    /** Convert exact z-up sections to the y-up branch representation consumed by the mesh builder. */
    private Branch branchFromSections(int level, int parent, float attach, float length, int sides,
                                      List<ExactSection> sections, Stream stream) {
        Branch branch = new Branch();
        branch.level = level;
        branch.parent = parent;
        branch.attach = attach;
        branch.length = length;
        branch.sides = Math.max(3, sides);
        branch.stream = stream;
        if (!sections.isEmpty()) branch.attachPointZup = sections.get(0).center.clone();
        branch.exactSections.addAll(sections);
        for (ExactSection section : sections) {
            branch.spine.add(zupToYup(section.center));
            branch.radii.add(section.radius);
            float[] across = new float[] {section.frame.get(0, 1), section.frame.get(1, 1), section.frame.get(2, 1)};
            branch.across.add(zupToYup(across));
        }
        return branch;
    }

    private static int[] locateExact(List<ExactSection> sections, float distance) {
        for (int i = 0; i < sections.size() - 1; i++) {
            if (distance < sections.get(i + 1).distance) {
                float span = sections.get(i + 1).distance - sections.get(i).distance;
                return new int[] {i, Float.floatToIntBits(span == 0 ? 0 : (distance - sections.get(i).distance) / span)};
            }
        }
        int i = Math.max(0, sections.size() - 2);
        return new int[] {i, Float.floatToIntBits(1f)};
    }

    /** sampleSptChild. Branch children reseed the hierarchy stream from a
     * global +3 counter; leaf candidates use the continuous hierarchy stream. */
    private static float[] sampleExactChild(float first, float last, float parentLength, int childIndex,
                                            boolean leaf, HierarchyState state) {
        SptExact.Random local;
        float lo = first, hi = last;
        if (leaf) {
            local = state.random.copy();
        } else {
            state.counter += 3;
            local = new SptExact.Random(state.counter);
            if (childIndex == 0) {
                lo = (float) (first + (last - first) * 0.85);
                hi = (float) (first + (last - first) * 0.95);
            }
        }
        float attach = (hi - lo) * local.next() + lo;
        float x = (attach - first) / (last - first);
        if (!leaf) {
            // Adanos reseeds the stream once more and consumes one value before
            // using it for prepareSptBranch/buildSptSectionChain.
            SptExact.Random reseeded = new SptExact.Random(state.counter);
            reseeded.next();
            local = reseeded;
        }
        state.random.copyFrom(local);
        return new float[] {attach, parentLength * attach, x};
    }

    private static float leafDimension(float relative, float absolute, float generatedSize) {
        return generatedSize > 0 ? relative * generatedSize : absolute;
    }

    private void prepareLeafPools(SptDefinition def, HierarchyState state) {
        for (int i = 0; i < def.leafMaps.size(); i++) {
            List<Integer> pool = def.leafMaps.get(i).alternate ? state.alternateCards : state.primaryCards;
            pool.add(i * 2);
            pool.add(i * 2 + 1);
        }
    }

    /** Exact random leaf-card pool selection. Note that Adanos starts in the
     * flag=1 pool and only switches to the flag=0 pool below the threshold. */
    private int selectLeafCard(SptDefinition def, HierarchyState state, float scalar) {
        List<Integer> pool = state.primaryCards;
        if (scalar > def.leafSettings.alternateThreshold && !state.alternateCards.isEmpty()) {
            if (state.random.next() <= def.leafSettings.alternateProbability) {
                pool = state.alternateCards;
            }
        }
        if (pool.isEmpty()) return -1;
        int index = 0;
        if (pool.size() != 1) {
            long multiplier = pool == state.primaryCards ? 1_000_000L : 100_000L;
            index = (int) (((long) (multiplier * state.random.next())) % pool.size());
        }
        return pool.get(index);
    }

    /** Adanos rejection is an axis-aligned cube overlap test, not Euclidean distance. */
    private boolean acceptsLeafPosition(SptDefinition def, HierarchyState state, float[] center, float radius) {
        if (def.leafSettings.collisionMode != 1 && def.leafSettings.collisionMode != 2) return true;
        for (float[] accepted : state.acceptedLeafCenters) {
            if (Math.abs(center[0] - accepted[0]) < radius
                    && Math.abs(center[1] - accepted[1]) < radius
                    && Math.abs(center[2] - accepted[2]) < radius) {
                return false;
            }
        }
        return true;
    }

    /** placeSptLeaf using the mutable hierarchy stream. Returns center in the z-up frame. */
    private float[] placeExactLeafExact(ExactSection section, float[] center, float x, float generatedSize,
                                        int divisor, SptCurve distanceCurve, HierarchyState state) {
        float curve = SptExact.curve(distanceCurve, x, state.random.next());
        float spread = generatedSize * curve / Math.max(1, divisor);
        float azimuth = state.random.next() * 360f - 180f;
        float[] localAxis = section.frame.transform(section.direction, true);
        SptExact.Mat3 frame = SptExact.Mat3.multiply(section.frame,
                SptExact.Mat3.axisRotation(azimuth, localAxis));
        frame = SptExact.Mat3.multiply(frame,
                SptExact.Mat3.axisRotation(60f, new float[]{0, 1, 0}));
        float[] outward = frame.transform(new float[]{1, 1, 0}, false);
        return new float[] {
            center[0] + outward[0] * spread,
            center[1] + outward[1] * spread,
            center[2] + outward[2] * spread,
            spread
        };
    }

    /** Generate leaf candidates while recursing into the final leaf hierarchy level. */
    private void growExactLeaves(List<ExactLeaf> leaves, List<Branch> branches, Branch parent, int parentIndex,
                                 int leafLevelIndex, SptDefinition def, float generatedSize, HierarchyState state) {
        SptDefinition.BranchLevel leafLevel = def.levels.get(leafLevelIndex);
        if (leafLevel.children == null || leafLevel.children.count() <= 0 || def.leafMaps.isEmpty()) return;
        int count = (int) Math.floor(parent.length * (leafLevel.children.count() / Math.max(generatedSize, 1e-6f)));
        float first = leafLevel.children.first(), last = leafLevel.children.last();
        if (!(last > first) || count <= 0) return;

        List<float[]> ancestorPoints = new ArrayList<>();
        List<Float> ancestorAttachments = new ArrayList<>();
        for (int at = parentIndex; at >= 0; at = branches.get(at).parent) {
            Branch ancestor = branches.get(at);
            ancestorPoints.add(ancestor.attachPointZup);
            ancestorAttachments.add(ancestor.attachX);
            if (ancestor.parent < 0) break;
        }

        for (int childIndex = 0; childIndex < count; childIndex++) {
            float[] sampled = sampleExactChild(first, last, parent.length, childIndex, true, state);
            float attachDistance = sampled[1];
            float x = sampled[2];
            int[] located = locateExact(parent.exactSections, attachDistance);
            int sectionIndex = located[0];
            float through = Float.intBitsToFloat(located[1]);
            ExactSection a = parent.exactSections.get(sectionIndex);
            ExactSection b = parent.exactSections.get(Math.min(sectionIndex + 1, parent.exactSections.size() - 1));
            float[] branchCenter = lerp3(a.center, b.center, through);
            float[] placed = placeExactLeafExact(a, branchCenter, x, generatedSize,
                    leafLevel.segments, leafLevel.length, state);
            float[] center = {placed[0], placed[1], placed[2]};

            int card = selectLeafCard(def, state, x);
            if (card < 0) continue;
            int typeIndex = card >> 1;
            SptDefinition.LeafMap map = def.leafMaps.get(typeIndex);
            float width = leafDimension(map.relativeWidth, map.absoluteWidth, def.size);
            float height = leafDimension(map.relativeHeight, map.absoluteHeight, def.size);
            if (!(width > 0 && height > 0)) continue;
            float radius = Math.max(width, height) * def.leafSettings.spacing;
            if (!acceptsLeafPosition(def, state, center, radius)) continue;

            // prepareSptLeafAttributes and sampleSptLeafColor each consume one
            // value after acceptance. The current mesh does not yet carry the
            // resulting wind group/color, but consuming the values keeps later
            // candidates on the exact stream.
            // prepareSptLeafAttributes: the attachment product starts at the
            // leaf's normalized attachment and multiplies the first ancestor
            // attachment scalars up to the orientation-group count. The group
            // variant value itself is consumed only when groups exist.
            float attachProduct = x;
            int productCount = Math.min(def.leafSettings.orientationGroups, ancestorAttachments.size());
            for (int ai = 0; ai < productCount; ai++) attachProduct *= ancestorAttachments.get(ai);
            if (def.leafSettings.orientationGroups > 0) state.random.next();
            float dimming = (1f - def.leafSettings.upward) * (1f - attachProduct) + attachProduct;
            dimming = (float) (Math.floor(dimming * 255f) / 255f);
            // sampleSptLeafColor: one signed variance random added to each
            // authored color channel, then dimmed. Gothic leaf colors are
            // usually white, so the red channel is the useful scalar shade.
            float colorRandom = state.random.next();
            float colorNoise = (2f * colorRandom - 1f) * map.colorVariance;
            float shade = Math.max(0f, Math.min(1f, (map.colorR + colorNoise) * dimming));
            state.acceptedLeafCenters.add(center.clone());
            ExactLeaf leaf = new ExactLeaf();
            leaf.center = zupToYup(center);
            leaf.spread = placed[3];
            leaf.width = width;
            leaf.height = height;
            leaf.mirrored = (card & 1) != 0;
            leaf.shade = shade;
            leaf.map = map;
            leaves.add(leaf);
        }
    }

    /** Depth-first exact hierarchy expansion using Adanos' shared hierarchy stream. */
    private void growExactChildren(List<Branch> branches, List<ExactLeaf> leaves, Branch parent, int parentIndex,
                                   int childLevel, SptDefinition def, float generatedSize,
                                   HierarchyState state, long seed) {
        if (childLevel >= def.levels.size()) return;
        if (childLevel == def.levels.size() - 1) {
            growExactLeaves(leaves, branches, parent, parentIndex, childLevel, def, generatedSize, state);
            return;
        }
        SptDefinition.BranchLevel childSettings = def.levels.get(childLevel);
        if (childSettings.children == null || childSettings.children.count() <= 0) return;
        int count = (int) Math.floor(parent.length * (childSettings.children.count() / Math.max(generatedSize, 1e-6f)));
        float first = childSettings.children.first(), last = childSettings.children.last();
        if (!(last > first)) return;
        for (int childIndex = 0; childIndex < count; childIndex++) {
            float[] sampled = sampleExactChild(first, last, parent.length, childIndex, false, state);
            float attach = sampled[0];
            float distance = sampled[1];
            float x = sampled[2];

            int[] located = locateExact(parent.exactSections, distance);
            int sectionIndex = located[0];
            float through = Float.intBitsToFloat(located[1]);
            ExactSection a = parent.exactSections.get(sectionIndex);
            ExactSection b = parent.exactSections.get(Math.min(sectionIndex + 1, parent.exactSections.size() - 1));
            float[] center = lerp3(a.center, b.center, through);
            float inheritedRadius = a.radius + (b.radius - a.radius) * through;

            ExactInitial initial = prepareInitial(childSettings, x, generatedSize, inheritedRadius, state.random);
            if (!(initial.length > 0)) continue;
            List<ExactSection> sections = buildChain(childSettings, initial, a.frame, a.direction, center, state.random);
            int ordinal = branches.size();
            Branch child = branchFromSections(childLevel, parentIndex, attach, initial.length, childSettings.ringSides,
                    sections, Stream.variant(seed).child(ordinal));
            child.attachX = x;
            branches.add(child);
            growExactChildren(branches, leaves, child, ordinal, childLevel + 1, def, generatedSize, state, seed);
        }
    }

    /** Grow the branch skeleton and exact leaf candidates. */
    private Skeleton growSkeleton(SptDefinition def, long seed) {
        Skeleton skeleton = new Skeleton();
        SptExact.Random random = new SptExact.Random((int) seed);
        SptExact.Random sizeRandom = random.copy();
        float generatedSize = (def.size - def.sizeVariance) + 2f * def.sizeVariance * sizeRandom.next();
        skeleton.unit = generatedSize * worldScale;
        if (def.levels.isEmpty()) return skeleton;
        HierarchyState state = new HierarchyState(random, (int) seed);
        prepareLeafPools(def, state);
        SptDefinition.BranchLevel trunk = def.levels.get(0);

        ExactInitial initial = prepareInitial(trunk, 0, generatedSize, -1, state.random);
        List<ExactSection> sections = buildChain(trunk, initial, SptExact.Mat3.identity(),
                new float[]{0, 0, 1}, new float[]{0, 0, 0}, state.random);
        skeleton.branches.add(branchFromSections(0, -1, 0, initial.length, trunk.ringSides, sections,
                Stream.variant(seed).child(0)));
        growExactChildren(skeleton.branches, skeleton.leaves, skeleton.branches.get(0), 0, 1,
                def, generatedSize, state, seed);
        return skeleton;
    }

    /** Trunk flare lobes. */
    private static final class Lobes {
        private final float[] centre, halfWidth, reach, height;
        private final float radialExponent, lengthExponent;

        Lobes(SptDefinition.Flare flare, Stream stream) {
            int count = Math.min(32, flare.count);
            centre = new float[count]; halfWidth = new float[count]; reach = new float[count]; height = new float[count];
            for (int i = 0; i < count; i++) {
                float drift = (1 - Math.max(0, Math.min(1, flare.balance))) * stream.signed(Use.FLARE_ANGLE, i) * 0.5f;
                centre[i] = TAU * (i + drift) / count;
                halfWidth[i] = (float) Math.toRadians(flare.influence + flare.influenceVariance * stream.signed(Use.FLARE_INFLUENCE, i));
                reach[i] = flare.distance + flare.distanceVariance * stream.signed(Use.FLARE_DISTANCE, i);
                height[i] = flare.length + flare.lengthVariance * stream.signed(Use.FLARE_LENGTH, i);
            }
            radialExponent = Math.max(0, flare.radialExponent);
            lengthExponent = Math.max(0, flare.lengthExponent);
        }

        float factor(float theta, float s) {
            float factor = 1;
            for (int i = 0; i < centre.length; i++) {
                float away = (float) Math.abs(((theta - centre[i] + Math.PI) % TAU + TAU) % TAU - Math.PI);
                if (away < halfWidth[i] && s < height[i]) {
                    factor += reach[i] * Math.pow(1 - away / halfWidth[i], radialExponent)
                            * Math.pow(1 - s / height[i], lengthExponent);
                }
            }
            return Math.max(0.05f, factor);
        }
    }

    /** Sweep one branch into a bark tube with caps. */
    private void tube(Mesh mesh, Branch branch, SptDefinition.BranchLevel settings, float unit, Lobes flare, float barkTwist, boolean vRandom) {
        int sides = branch.sides, segments = branch.segments();
        float around = settings.barkUAbsolute ? settings.barkUTiling : settings.barkUTiling * TAU * branch.radii.get(0) / unit;
        float along = settings.barkVAbsolute ? settings.barkVTiling : settings.barkVTiling * branch.length / unit;
        float offset = vRandom ? branch.stream.unit(Use.BARK_OFFSET, 0) : 0;

        int base = mesh.positions.size();
        int capStartNormalIdx = -1, capEndNormalIdx = -1;
        float capStartV = 0, capEndV = 0;
        Vec3 capStartN = Vec3.Y, capEndN = Vec3.Y;
        for (int ring = 0; ring <= segments; ring++) {
            float s = ring / (float) segments;
            Vec3 before = branch.direction(Math.max(0, ring - 1));
            Vec3 after = branch.direction(Math.min(segments - 1, ring));
            Vec3 tangent = before.add(after).normalizeOr(after);
            Vec3 across = branch.across.get(Math.min(segments - 1, ring));
            across = across.sub(tangent.mul(across.dot(tangent))).normalizeOr(tangent.anyOrthonormal());
            Vec3 side = tangent.cross(across);
            float v = s * along + offset;
            for (int j = 0; j <= sides; j++) {
                float theta = TAU * j / sides;
                Vec3 outward = across.mul((float) Math.cos(theta)).add(side.mul((float) Math.sin(theta)));
                float radius = branch.radii.get(ring) * (flare != null ? flare.factor(theta, s) : 1);
                float u = j / (float) sides * around + barkTwist * s;
                mesh.push(branch.spine.get(ring).add(outward.mul(radius)), outward, u, v);
            }
            if (ring == 0) { capStartN = tangent.mul(-1); capStartV = v; }
            if (ring == segments) { capEndN = tangent; capEndV = v; }
        }
        java.util.function.IntBinaryOperator at = new java.util.function.IntBinaryOperator() {
            @Override public int applyAsInt(int ring, int j) { return base + ring * (sides + 1) + j; }
        };
        for (int ring = 0; ring < segments; ring++) {
            for (int j = 0; j < sides; j++) {
                mesh.indices.add(at.applyAsInt(ring, j));
                mesh.indices.add(at.applyAsInt(ring, j + 1));
                mesh.indices.add(at.applyAsInt(ring + 1, j));
                mesh.indices.add(at.applyAsInt(ring, j + 1));
                mesh.indices.add(at.applyAsInt(ring + 1, j + 1));
                mesh.indices.add(at.applyAsInt(ring + 1, j));
            }
        }
        int cap0 = mesh.push(branch.spine.get(0), capStartN, 0, capStartV);
        int cap1 = mesh.push(branch.spine.get(segments), capEndN, 0, capEndV);
        for (int j = 0; j < sides; j++) {
            mesh.indices.add(at.applyAsInt(0, j + 1));
            mesh.indices.add(at.applyAsInt(0, j));
            mesh.indices.add(cap0);
            mesh.indices.add(at.applyAsInt(segments, j));
            mesh.indices.add(at.applyAsInt(segments, j + 1));
            mesh.indices.add(cap1);
        }
    }

    /** Generate the complete tree. Seed is fixed per species variant (the original uses seed 1). */
    public Tree generate(SptDefinition def, long seed) {
        Tree tree = new Tree();
        Skeleton skeleton = growSkeleton(def, seed);
        List<Branch> branches = skeleton.branches;
        float unit = skeleton.unit;
        tree.unit = unit;

        // bark tubes per level, trunk first; trunk gets flare lobes
        Stream flareStream = Stream.variant(seed).child(1).child(def.flare.seed);
        Lobes lobes = new Lobes(def.flare, flareStream);
        for (int level = 0; level < def.levels.size(); level++) {
            SptDefinition.BranchLevel settings = def.levels.get(level);
            if (settings.leafLevel) continue; // leaf blocks place cards/fronds; they are not bark branches
            for (Branch branch : branches) {
                if (branch.level != level) continue;
                tube(tree.bark, branch, settings, unit, level == 0 ? lobes : null, def.barkTwist, def.barkVRandom);
            }
        }

        // leaf cards on the last branch level
        if (!def.leafMaps.isEmpty()) {
            buildLeaves(def, tree, skeleton.leaves);
        }

        // frond ribbons on the frond level (fallback: last level)
        if (def.fronds.enabled) {
            buildFronds(def, tree, branches, unit);
        }
        return tree;
    }

    private void buildLeaves(SptDefinition def, Tree tree, List<ExactLeaf> exactLeaves) {
        for (ExactLeaf leaf : exactLeaves) {
            // SpeedTreeRT leaf cards are view-facing at draw time. Keep the
            // authored two-dimensional card in the tree's local XY plane; the
            // vertex shader rotates those offsets toward the camera.
            Vec3 cardRight = Vec3.X;
            Vec3 cardUp = Vec3.Y;
            pushCard(tree.leaves, leaf.center, cardRight, cardUp, new Vec3(0, 0, 1),
                    leaf.map, leaf.width, leaf.height, 0.3f, leaf.mirrored, leaf.shade);
        }
    }

    private static final int[][] CORNERS = {{1, 1}, {0, 1}, {0, 0}, {1, 0}};
    private static final int[] TRIS = {2, 3, 0, 2, 0, 1};

    private void pushCard(Mesh mesh, Vec3 anchor, Vec3 right, Vec3 up, Vec3 normal,
                          SptDefinition.LeafMap map, float width, float height, float curvature, boolean mirrored,
                          float shade) {
        int base = mesh.positions.size();
        float[] region = map.region;
        for (int corner = 0; corner < 4; corner++) {
            float x = CORNERS[corner][0], y = CORNERS[corner][1];
            Vec3 offset = right.mul((x - map.originX) * width).add(up.mul((y - map.originY) * height));
            Vec3 outwardDir = right.mul((x - 0.5f) * width).add(up.mul((y - 0.5f) * height)).normalizeOrZero();
            Vec3 n = normal.add(outwardDir.mul(curvature)).normalizeOr(normal);
            float[][] points = mirrored && map.mirroredPoints != null ? map.mirroredPoints : map.points;
            float u, vRaw;
            if (points != null) {
                u = points[corner][0];
                vRaw = points[corner][1];
            } else {
                u = x >= 0.5f ? region[2] : region[0];
                vRaw = y >= 0.5f ? region[3] : region[1];
            }
            mesh.pushCentered(anchor.add(offset), anchor, n, u, vRaw, shade);
        }
        for (int t : TRIS) mesh.indices.add(base + t);
    }

    private void buildFronds(SptDefinition def, Tree tree, List<Branch> branches, float unit) {
        SptDefinition.FrondSettings settings = def.fronds;
        int lastLevel = def.levels.size() - 1;
        int fl = settings.level >= 0 ? Math.min(settings.level, lastLevel) : lastLevel;
        List<Integer> carriers = new ArrayList<>();
        for (int i = 0; i < branches.size(); i++) {
            if (branches.get(i).level == fl) carriers.add(i);
        }
        if (carriers.isEmpty()) {
            int fallback = Math.max(0, lastLevel - 1);
            for (int i = 0; i < branches.size(); i++) {
                if (branches.get(i).level == fallback) carriers.add(i);
            }
        }
        if (carriers.isEmpty()) return;

        // shares mirror leaf placement count
        SptDefinition.BranchLevel leafLevel = def.levels.get(lastLevel);
        float count = leafLevel.children != null ? leafLevel.children.count() : 0;
        float[] lengths = new float[carriers.size()];
        for (int c = 0; c < carriers.size(); c++) lengths[c] = branches.get(carriers.get(c)).length;
        int[] shares = apportion(Math.max(0, Math.round(count)), lengths);
        float first = leafLevel.children != null ? Math.max(0, Math.min(1, leafLevel.children.first())) : 0.3f;
        float last = leafLevel.children != null ? Math.max(first, Math.min(1, leafLevel.children.last())) : 1f;

        float baseW = def.leafMaps.isEmpty() ? 0.3f : def.leafMaps.get(0).width;
        float baseH = def.leafMaps.isEmpty() ? 0.6f : def.leafMaps.get(0).height;
        float frondLen = Math.max(0.1f, baseH * unit * settings.sizeFactor);
        float frondWid = Math.max(0.02f, baseW * unit * settings.sizeFactor * 1.1f);
        int segs = Math.max(2, settings.segments);

        float[] quad = settings.quads.isEmpty() ? new float[]{0, 0, 1, 1} : settings.quads.get(0);
        float umin = quad[0], vmin = quad[1], umax = quad[2], vmax = quad[3];

        float droopMin = Math.max(0, Math.min(80, settings.minAngle - 270)) * 0.4f;
        float droopMax = Math.max(droopMin, Math.max(droopMin, Math.min(85, settings.maxAngle - 270)) * 0.4f);

        for (int c = 0; c < carriers.size(); c++) {
            Branch branch = branches.get(carriers.get(c));
            Stream carrier = branch.stream.child(0xffffffffL).child(77);
            float turn = carrier.unit(Use.AZIMUTH_OFFSET, 0) * TAU;
            int share = shares[c];
            for (int j = 0; j < share; j++) {
                Stream stream = carrier.child(j + 1000);
                float place = (j + stream.unit(Use.ATTACH, 0)) / share;
                float along = Math.max(0.3f, Math.min(1, first + (last - first) * place));
                float[] through = new float[1];
                branch.segmentAt(along, through);
                int si = Math.min((int) (Math.max(0, Math.min(1, along)) * branch.segments()), branch.segments() - 1);
                Vec3 site = branch.spine.get(si).lerp(branch.spine.get(si + 1), through[0]);
                Vec3 tangent = branch.direction(si);
                float azimuth = turn + j * GOLDEN_ANGLE;
                Vec3 outward = Quat.fromAxisAngle(tangent, azimuth).rotate(branch.across.get(si));

                float droop = (float) Math.toRadians(droopMin + (droopMax - droopMin) * stream.unit(Use.LEAF_TILT, 0));
                Vec3 upWorld = Vec3.Y;
                Vec3 horiz = outward.sub(upWorld.mul(outward.dot(upWorld)));
                if (horiz.lengthSquared() < 1e-6f) horiz = tangent.sub(upWorld.mul(tangent.dot(upWorld)));
                horiz = horiz.normalizeOr(Vec3.X);
                Vec3 side = horiz.cross(upWorld).normalizeOr(new Vec3(0, 0, 1));

                // walk the drape: from horiz tilted down, easing toward vertical
                Vec3 pos = site.add(outward.mul(0.02f * unit));
                List<Vec3> centers = new ArrayList<>();
                centers.add(pos);
                float segLen = frondLen / segs;
                for (int s = 0; s < segs; s++) {
                    float t0 = s / (float) segs, t1 = (s + 1) / (float) segs;
                    float a0 = droop + (0.96f - droop) * t0 * t0;
                    float a1 = droop + (0.96f - droop) * t1 * t1;
                    float amid = (a0 + a1) * 0.5f;
                    Vec3 dir = horiz.mul((float) Math.cos(amid)).sub(upWorld.mul((float) Math.sin(amid))).normalizeOr(horiz);
                    pos = pos.add(dir.mul(segLen));
                    centers.add(pos);
                }

                int base = tree.fronds.positions.size();
                for (int s = 0; s <= segs; s++) {
                    float t = s / (float) segs;
                    float half = frondWid * 0.5f * (1 - 0.75f * t);
                    float ve = 1 - (vmin + (vmax - vmin) * t);
                    Vec3 center = centers.get(s);
                    tree.fronds.push(center.sub(side.mul(half)), horiz, umin, ve);
                    tree.fronds.push(center.add(side.mul(half)), horiz, umax, ve);
                }
                for (int s = 0; s < segs; s++) {
                    int r0 = base + s * 2, r1 = r0 + 2;
                    tree.fronds.indices.add(r0); tree.fronds.indices.add(r0 + 1); tree.fronds.indices.add(r1);
                    tree.fronds.indices.add(r0 + 1); tree.fronds.indices.add(r1 + 1); tree.fronds.indices.add(r1);
                }
            }
        }
    }
}
