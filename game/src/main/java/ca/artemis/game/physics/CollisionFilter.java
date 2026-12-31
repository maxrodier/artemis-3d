package ca.artemis.game.physics;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Decides which cooked meshsets are collision geometry. Rules are name based (the cooked data
 * carries no gameplay flags); {@code collision_overrides.tsv} next to the cooked assets
 * ("stem<TAB>SOLID|IGNORE", '#' comments) overrides them without a recook. The report tool
 * (CollisionReport) lists every stem with its category for review.
 */
public final class CollisionFilter {

    public enum Category { LANDSCAPE, SOLID, IGNORE }

    private static final Pattern NEVER_SOLID = Pattern.compile(
        ".*(plant|tree|bush|grass|fern|brush|herb|root|branch|mushroom|leaf|flower|ivy|crop|reed|lily|vine|"
        + "seamesh|rivermesh|oceanmesh|spiderweb|decal|corpse|icicle_small|particle|fx_|light|lamp|banner|flag|rope|chain|"
        + "cloth|curtain|carpet|blanket|markise|sheet|sack|plate|bottle|cup|bowl|book|scroll|paper|tankard|spoon|coin|"
        + "candle|skull|bone|feather|fish|water|camouflage|snowcover|world_border|"
        + "cobweb|smoke|fire|mist|cloud|sky|wallhang|wallapp|shelfstuff|stuff|pots|hang|net_).*");
    private static final Pattern SOLID = Pattern.compile(
        ".*(stone|rock|cliff|ruin|house|hut|bridge|tower|castle|fence|grave|crystal|icicle|pillar|arch|stair|"
        + "monolith|dolmen|wall|gate|door|temple|palisade|fortress|cabin|barrack|mine|dock|pier|ship|boat|"
        + "well|tent|statue|obelisk|altar|column|cage|barrel|crate|table|bench|chest|ladder|bed|stable|windmill|"
        + "mill|forge|anvil|stove|oven|shelf|cupboard|wagon|waggon|cart|torch|stump|logs|rottentree|oldtree|"
        + "dungeon|cave|tempel|monastery|palace|stronghold|arena|jail|excavat|excervat|promenade|chimney|"
        + "gazebo|shed|stage|gallows|pillory|crane|podest|scaffold|ramp|level_|bookshelf|counter|fireplace|"
        + "fountain|strawbale|dunghill|plow|loom|winesqueezer|parawan|woodenbars).*");

    private final Map<String, Category> overrides = new HashMap<>();

    public CollisionFilter() {}

    public CollisionFilter(Path overrideFile) {
        if (overrideFile == null || !Files.exists(overrideFile)) return;
        try {
            for (String line : Files.readAllLines(overrideFile)) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] t = line.split("\t");
                if (t.length >= 2) overrides.put(t[0], Category.valueOf(t[1].strip().toUpperCase()));
            }
        } catch (IOException | IllegalArgumentException e) {
            System.out.println("[collision] bad overrides file " + overrideFile + ": " + e.getMessage());
        }
    }

    /**
     * Classify a meshset. diameterM is the world-space bounding diameter of the instance
     * (bounding sphere radius x 2 x instance scale). Anything not matched by the name rules
     * is solid at >= 0.5m: the stepper handles low obstacles, and flat small clutter is the
     * only thing worth ignoring - most of it is future pickup items (P5), not static collision.
     */
    public Category classify(String stem, float diameterM) {
        Category o = overrides.get(stem);
        if (o != null) return o;
        String s = stem.toLowerCase();
        if (s.contains("_landscape_cell_")) return Category.LANDSCAPE;
        if (NEVER_SOLID.matcher(s).matches() && !s.matches(".*(icicle_bigrocks|stone|rock|ruin|house|hut|stump|rottentree|oldtree|bookshelf|shelfbook|bookstand|cupboard|fireplace|firebasin|fishing|fire_pelvis|campfire|fire_cage).*")) return Category.IGNORE;
        if (SOLID.matcher(s).matches()) return Category.SOLID;
        return diameterM >= 0.5f ? Category.SOLID : Category.IGNORE;
    }

    public boolean isCollision(String stem, float diameterM) {
        return classify(stem, diameterM) != Category.IGNORE;
    }
}
