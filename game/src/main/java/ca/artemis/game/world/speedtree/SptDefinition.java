package ca.artemis.game.world.speedtree;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The typed tree definition the generator reads: trunk + branch levels, leaf
 * maps, frond settings, flare parameters. Tag semantics per the reverse-engineered
 * map (see docs/TREES.md); names are provisional where the original engine's
 * usage is not yet excavated.
 */
public final class SptDefinition {

    /** How the children of a level are placed on their parents. */
    public record Children(float first, float last, float count) { }

    /** Settings of the trunk or one branch level. */
    public static final class BranchLevel {
        public Children children;           // null for the trunk
        public SptCurve disturbance;        // 6000
        public SptCurve gravity;            // 6001
        public SptCurve flexibility;        // 6002
        public SptCurve flexibilityProfile; // 6003
        public SptCurve length;             // 6004
        public SptCurve radius;             // 6005
        public SptCurve radiusProfile;      // 6006
        public SptCurve startAngle;         // 6007
        public int ringSides;               // 6008
        public int segments;                // 6009
        public float sectionSpacing = 1;      // first 16002 scalar of the matching flare record
        public float barkUTiling = 1;       // 6013
        public float barkVTiling = 1;       // 6014
        public boolean barkUAbsolute;       // 6015
        public boolean barkVAbsolute;       // 6016
        public float barkTwist;             // 15003: U turns gained over the branch
        public boolean barkVOffset;         // 15002: per-branch V offset
        public SptCurve gravityProfile;     // 6017
        public boolean leafLevel;
        public final Flare flare = new Flare();   // the matching 16002-16012 record, in level order
    }

    /** Global leaf placement/appearance settings from section 1003. */
    public static final class LeafSettings {
        public float alternateThreshold;    // 3000: attachment scalar below which alternate types may be used
        public int orientationGroups = 1;   // 3001
        public float alternateProbability;  // 3002
        public float spacing = 1;           // 3007, multiplied by the larger card dimension
        public int collisionMode;             // 3008: 1/2 enable the rejection grid
        public boolean rotateUpward;        // 3009
        public float upward = 1;            // 3010
        public int lodCount = 1;            // 9011
        public float lodSizeStep;           // 9009: per-LOD card growth
        public float lodKeepThreshold;      // 9010: merged leaf kept when draw > this
    }

    /** One leaf type record (section 1007). Widths/heights are tree-size-relative
     * when nonzero; absolute dimensions are the fallback used by Adanos. */
    public static final class LeafMap {
        public boolean alternate;             // 4000
        public float colorR = 1, colorG = 1, colorB = 1; // 4001
        public float colorVariance;           // 4002
        public String texture = "";           // 4003
        public float originX, originY;        // 4004
        public float relativeWidth, relativeHeight;   // 4005
        public float absoluteWidth, absoluteHeight;   // 4006
        public float orientationVariance;     // legacy name used by the mesh builder; currently colorVariance
        public float width, height;           // runtime dimensions after prepareSptLeafTypes
        public float[] region;                // [u0,v0,u1,v1] bounds of the unmirrored card
        public float[][] points;              // exact four UV points of the unmirrored card
        public float[][] mirroredPoints;      // exact four UV points of the mirrored card
    }

    /** One frond texture record: tags 14002..14006; record i uses atlas quad i. */
    public static final class FrondTexture {
        public float aspect = 1, scale = 1;   // 14003, 14004
        public float minAngle, maxAngle;      // 14005, 14006: roll range in degrees
    }

    /** The one frond component. */
    public static final class FrondSettings {
        public boolean enabled;
        public int level = -1;              // 13002: which branch level carries fronds
        public int mode;                    // 13003
        public int blades;                  // 13004
        public int segments = 1;            // 13006
        public SptCurve profile;             // 13005: cross-section height, center (0) to edge (1)
        public final List<FrondTexture> textures = new ArrayList<>();
        public float sizeFactor = 1;        // last record's values, used by TreeGenerator
        public float minAngle, maxAngle;
        public int lodCount = 1;            // 13009: value + (value == 0)
        public float lodFractionFirst = 1;  // 13010: weight fraction kept at frond LOD 0
        public float lodFractionLast;       // 13011: weight fraction at the last frond LOD
        public float lodRandomness;         // 13012: priority randomization factor
        public float lodAutoDelta;          // 13013: auto-include threshold delta from 1.0
        public List<float[]> quads = new ArrayList<>();   // 10004 atlas regions
    }

    /** Trunk base flare (roots). */
    public static final class Flare {
        public int count;                   // 16003
        public float balance;               // 16004
        public float influence;             // 16005
        public float influenceVariance;     // 16006
        public float radialExponent = 1;    // 16007
        public float distance;              // 16008
        public float distanceVariance;      // 16009
        public float length = 1;            // 16010
        public float lengthVariance;        // 16011
        public float lengthExponent = 1;    // 16012
        public long seed;                   // 16013
    }

    public String barkTexture = "";
    public String compositeTexture = "";
    public long mainSeed;                   // 2005
    public float size = 1;                  // 2006
    public float sizeVariance;              // 2007
    public float barkTwist;                 // 15003
    public boolean barkVRandom;             // 15002
    public final List<BranchLevel> levels = new ArrayList<>();
    public final LeafSettings leafSettings = new LeafSettings();
    public final List<LeafMap> leafMaps = new ArrayList<>();
    /** Branch LOD selection (tags 9007, 9012, 9008, 9013, 9014). */
    public static final class BranchLod {
        public int count = 1;
        public float first = 1, last = 1;   // weight fraction kept at the first and last LOD
        public float randomness, autoDelta;
    }

    public final BranchLod branchLod = new BranchLod();
    public final List<float[]> leafQuads = new ArrayList<>();   // 10002 atlas regions
    public final FrondSettings fronds = new FrondSettings();
    public final Flare flare = new Flare();

    /** Read a parsed scene into the typed definition. */
    public static SptDefinition read(SptScene scene) {
        SptDefinition def = new SptDefinition();
        def.barkTexture = scene.stringTag(2000, "");
        def.compositeTexture = scene.stringTag(20002, "");
        def.mainSeed = scene.first(2005) != null ? scene.first(2005).word(0) : 0;
        def.size = scene.floatTag(2006, 1);
        def.sizeVariance = scene.floatTag(2007, 0);
        def.barkTwist = scene.floatTag(15003, 0);
        def.barkVRandom = scene.first(15002) != null && scene.first(15002).payload()[0] != 0;
        def.leafQuads.addAll(scene.leafQuads());

        List<SptScene.Level> levels = scene.levels();
        if (levels != null) {
            for (SptScene.Level sl : levels) {
                BranchLevel level = new BranchLevel();
                if (sl.genFirst != null || sl.genLast != null || sl.genFrequency != null) {
                    level.children = new Children(
                            sl.genFirst != null ? sl.genFirst : 0,
                            sl.genLast != null ? sl.genLast : 1,
                            sl.genFrequency != null ? sl.genFrequency : 0);
                }
                level.disturbance = sl.curve(6000);
                level.gravity = sl.curve(6001);
                level.flexibility = sl.curve(6002);
                level.flexibilityProfile = sl.curve(6003);
                level.length = sl.curve(6004);
                level.radius = sl.curve(6005);
                level.radiusProfile = sl.curve(6006);
                level.startAngle = sl.curve(6007);
                level.ringSides = sl.settings.get(6008) != null ? (int) sl.settings.get(6008).word(0) : 4;
                level.segments = sl.settings.get(6009) != null ? (int) sl.settings.get(6009).word(0) : 1;
                level.barkUTiling = sl.f(6013, 1);
                level.barkVTiling = sl.f(6014, 1);
                level.barkUAbsolute = sl.settings.get(6015) != null && sl.settings.get(6015).payload()[0] != 0;
                level.barkVAbsolute = sl.settings.get(6016) != null && sl.settings.get(6016).payload()[0] != 0;
                level.gravityProfile = sl.curve(6017);
                java.util.List<Float> spacings = scene.levelSpacings();
                if (def.levels.size() < spacings.size()) level.sectionSpacing = spacings.get(def.levels.size());
                java.util.List<java.util.Map<Integer, SptParser.Item>> flareRecs = scene.flareRecords();
                if (def.levels.size() < flareRecs.size()) {
                    java.util.Map<Integer, SptParser.Item> rec = flareRecs.get(def.levels.size());
                    java.util.function.Function<Integer, Float> ff = t -> {
                        SptParser.Item it = rec.get(t);
                        return it == null ? null : it.floatAt(0);
                    };
                    SptParser.Item cnt = rec.get(16003);
                    level.flare.count = cnt == null ? 0 : (int) cnt.word(0);
                    if (ff.apply(16004) != null) level.flare.balance = ff.apply(16004);
                    if (ff.apply(16005) != null) level.flare.influence = ff.apply(16005);
                    if (ff.apply(16006) != null) level.flare.influenceVariance = ff.apply(16006);
                    if (ff.apply(16007) != null) level.flare.radialExponent = ff.apply(16007);
                    if (ff.apply(16008) != null) level.flare.distance = ff.apply(16008);
                    if (ff.apply(16009) != null) level.flare.distanceVariance = ff.apply(16009);
                    if (ff.apply(16010) != null) level.flare.length = ff.apply(16010);
                    if (ff.apply(16011) != null) level.flare.lengthVariance = ff.apply(16011);
                    if (ff.apply(16012) != null) level.flare.lengthExponent = ff.apply(16012);
                }
                level.leafLevel = sl.isLeaf;
                def.levels.add(level);
            }
        }

        // Leaf settings and type records. Adanos reads these from the leaf
        // sections, not from the branch-level blocks: 3002 is the alternate-type
        // probability, 3007 the spacing factor, and 3010 the upward-turning
        // strength. Type dimensions are relative when nonzero, absolute otherwise.
        def.leafSettings.alternateThreshold = scene.floatTag(3000, 0);
        if (scene.first(3001) != null) def.leafSettings.orientationGroups = (int) scene.first(3001).word(0);
        def.leafSettings.alternateProbability = scene.floatTag(3002, 0);
        def.leafSettings.spacing = scene.floatTag(3007, 1);
        def.leafSettings.collisionMode = scene.first(3008) == null ? 0 : (int) scene.first(3008).word(0);
        def.leafSettings.rotateUpward = scene.first(3009) != null && scene.first(3009).payload()[0] != 0;
        def.leafSettings.upward = scene.floatTag(3010, 1);

        if (scene.first(9011) != null) def.leafSettings.lodCount = (int) scene.first(9011).word(0);
        def.leafSettings.lodSizeStep = scene.floatTag(9009, 0);
        def.leafSettings.lodKeepThreshold = scene.floatTag(9010, 0);

        if (scene.first(9007) != null) def.branchLod.count = (int) scene.first(9007).word(0);
        def.branchLod.first = scene.floatTag(9012, 1);
        def.branchLod.last = scene.floatTag(9008, 1);
        def.branchLod.randomness = scene.floatTag(9013, 0);
        def.branchLod.autoDelta = scene.floatTag(9014, 0);

        List<SptParser.Item> twists = scene.withTag(15003), offsets = scene.withTag(15002);
        for (int l = 0; l < def.levels.size(); l++) {
            if (l < twists.size()) def.levels.get(l).barkTwist = twists.get(l).floatAt(0);
            if (l < offsets.size()) def.levels.get(l).barkVOffset = offsets.get(l).payload()[0] != 0;
        }

        List<float[]> pointQuads = scene.leafQuadPoints();
        int typeIndex = -1;
        LeafMap openType = null;
        for (SptParser.Item e : scene.entries) {
            int tag = (int) e.tag();
            if (tag == 1007) {
                openType = new LeafMap();
                typeIndex++;
                if (typeIndex < def.leafQuads.size()) {
                    float[] bounds = def.leafQuads.get(typeIndex);
                    openType.region = bounds;
                } else {
                    openType.region = new float[]{0, 0, 1, 1};
                }
                if (typeIndex * 2 + 1 < pointQuads.size()) {
                    openType.points = unflattenQuad(pointQuads.get(typeIndex * 2));
                    openType.mirroredPoints = unflattenQuad(pointQuads.get(typeIndex * 2 + 1));
                }
                continue;
            }
            if (tag == 1008) {
                if (openType != null) {
                    finishLeafMap(openType);
                    def.leafMaps.add(openType);
                }
                openType = null;
                continue;
            }
            if (openType == null) continue;
            switch (tag) {
                case 4000 -> openType.alternate = e.payload().length != 0 && e.payload()[0] != 0;
                case 4001 -> {
                    openType.colorR = e.floatAt(0);
                    openType.colorG = e.floatAt(1);
                    openType.colorB = e.floatAt(2);
                }
                case 4002 -> {
                    openType.colorVariance = e.floatAt(0);
                    openType.orientationVariance = e.floatAt(0);
                }
                case 4003 -> openType.texture = e.text();
                case 4004 -> {
                    openType.originX = e.floatAt(0);
                    openType.originY = e.floatAt(1);
                }
                case 4005 -> {
                    openType.relativeWidth = e.floatAt(0);
                    openType.relativeHeight = e.floatAt(1);
                }
                case 4006 -> {
                    openType.absoluteWidth = e.floatAt(0);
                    openType.absoluteHeight = e.floatAt(1);
                }
                default -> { }
            }
        }

        // frond component
        Map<Integer, SptParser.Item> fr = scene.frondEntries();
        def.fronds.enabled = fr.containsKey(13007) && fr.get(13007).payload()[0] != 0;
        if (fr.containsKey(13002)) def.fronds.level = (int) fr.get(13002).word(0);
        if (fr.containsKey(13003)) def.fronds.mode = (int) fr.get(13003).word(0);
        if (fr.containsKey(13004)) def.fronds.blades = (int) fr.get(13004).word(0);
        if (fr.containsKey(13005)) def.fronds.profile = SptCurve.parse(fr.get(13005).text());
        if (fr.containsKey(13006)) def.fronds.segments = (int) fr.get(13006).word(0);
        if (fr.containsKey(13009)) {
            int v = (int) fr.get(13009).word(0);
            def.fronds.lodCount = v + (v == 0 ? 1 : 0);
        }
        if (fr.containsKey(13010)) def.fronds.lodFractionFirst = fr.get(13010).floatAt(0);
        if (fr.containsKey(13011)) def.fronds.lodFractionLast = fr.get(13011).floatAt(0);
        if (fr.containsKey(13012)) def.fronds.lodRandomness = fr.get(13012).floatAt(0);
        if (fr.containsKey(13013)) def.fronds.lodAutoDelta = fr.get(13013).floatAt(0);
        for (SptParser.Item e : scene.entries) {
            int tag = (int) e.tag();
            if (tag == 14002) def.fronds.textures.add(new FrondTexture());
            if (tag < 14003 || tag > 14006 || def.fronds.textures.isEmpty()) continue;
            FrondTexture t = def.fronds.textures.get(def.fronds.textures.size() - 1);
            switch (tag) {
                case 14003 -> t.aspect = e.floatAt(0);
                case 14004 -> t.scale = e.floatAt(0);
                case 14005 -> t.minAngle = e.floatAt(0);
                default -> t.maxAngle = e.floatAt(0);
            }
        }
        if (!def.fronds.textures.isEmpty()) {
            FrondTexture last = def.fronds.textures.get(def.fronds.textures.size() - 1);
            def.fronds.sizeFactor = last.scale;
            def.fronds.minAngle = last.minAngle;
            def.fronds.maxAngle = last.maxAngle;
        }
        def.fronds.quads.addAll(scene.frondQuads());

        // flare
        if (scene.first(16003) != null) def.flare.count = (int) scene.first(16003).word(0);
        def.flare.balance = scene.floatTag(16004, 0);
        def.flare.influence = scene.floatTag(16005, 0);
        def.flare.influenceVariance = scene.floatTag(16006, 0);
        def.flare.radialExponent = scene.floatTag(16007, 1);
        def.flare.distance = scene.floatTag(16008, 0);
        def.flare.distanceVariance = scene.floatTag(16009, 0);
        def.flare.length = scene.floatTag(16010, 1);
        def.flare.lengthVariance = scene.floatTag(16011, 0);
        def.flare.lengthExponent = scene.floatTag(16012, 1);
        if (scene.first(16013) != null) def.flare.seed = scene.first(16013).word(0);
        return def;
    }

    private static float[][] unflattenQuad(float[] flat) {
        return new float[][] {
            {flat[0], flat[1]}, {flat[2], flat[3]}, {flat[4], flat[5]}, {flat[6], flat[7]}
        };
    }

    private static void finishLeafMap(LeafMap map) {
        if (map.points == null) {
            float[] r = map.region;
            map.points = new float[][] {{r[2], r[3]}, {r[0], r[3]}, {r[0], r[1]}, {r[2], r[1]}};
        }
        if (map.mirroredPoints == null) {
            float[][] p = map.points;
            map.mirroredPoints = new float[][] {p[1].clone(), p[0].clone(), p[3].clone(), p[2].clone()};
        }
    }
}
