package ca.artemis.game.world.speedtree;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A parsed .spt definition: the tag entries plus the semantic level grouping.
 *
 * Levels: settings blocks bounded by tags 1016/1017, trunk first, leaf block last.
 * Generation values (6010-6012) are stored ONE BLOCK EARLY — a level's first/last
 * generation point and frequency sit in the block before it. Frond settings are
 * not per-level: tags 13000-14999 describe the one frond component.
 */
public final class SptScene {

    static final int LEVEL_OPEN = 1016;
    static final int LEVEL_CLOSE = 1017;
    static final int LEVEL_COUNT_TAG = 1014;
    /** first generation point, last point, frequency — stored in the block before the level they describe */
    static final int GEN_FIRST = 6010, GEN_LAST = 6011, GEN_FREQ = 6012;

    final List<SptParser.Item> entries;

    private SptScene(List<SptParser.Item> entries) {
        this.entries = entries;
    }

    public static SptScene parse(byte[] bytes) throws IOException {
        SptParser.Walk walk = SptParser.parse(bytes);
        return new SptScene(walk.items());
    }

    List<SptParser.Item> withTag(int tag) {
        List<SptParser.Item> out = new ArrayList<>();
        for (SptParser.Item e : entries) if (e.tag() == tag) out.add(e);
        return out;
    }

    SptParser.Item first(int tag) {
        for (SptParser.Item e : entries) if (e.tag() == tag) return e;
        return null;
    }

    float floatTag(int tag, float fallback) {
        SptParser.Item e = first(tag);
        return e == null ? fallback : e.floatAt(0);
    }

    String stringTag(int tag, String fallback) {
        SptParser.Item e = first(tag);
        return e == null ? fallback : e.text();
    }

    /** Leaf texture quads (tag 10002) as [u0,v0,u1,v1] bounds. */
    List<float[]> leafQuads() {
        SptParser.Item e = first(10002);
        return e == null ? List.of() : e.quadBounds();
    }

    /** Leaf texture quads as exact corner points. Adanos stores two cards for
     * every authored rectangle: first the authored order, then its horizontal
     * mirror. The result therefore has 2*n quads. */
    List<float[]> leafQuadPoints() {
        SptParser.Item e = first(10002);
        if (e == null) return List.of();
        List<float[]> out = new ArrayList<>();
        int count = (int) e.word(0);
        for (int q = 0; q < count; q++) {
            int base = 1 + q * 8;
            float[] p = new float[8];
            for (int i = 0; i < 8; i++) p[i] = e.floatAt(base + i);
            out.add(p.clone());
            out.add(new float[] {p[2], p[3], p[0], p[1], p[6], p[7], p[4], p[5]});
        }
        return out;
    }

    /** Frond texture quads (tag 10003) as bounds. */
    List<float[]> frondQuads() {
        SptParser.Item e = first(10004);
        return e == null ? List.of() : e.quadBounds();
    }

    /** One level's settings block with the generation triple of the NEXT level removed. */
    static final class Level {
        final Map<Integer, SptParser.Item> settings = new TreeMap<>();
        /** generation first/last/frequency applying to THIS level (read from the block before); null for trunk */
        Float genFirst, genLast, genFrequency;
        boolean isLeaf;

        float f(int tag, float fallback) {
            SptParser.Item e = settings.get(tag);
            return e == null ? fallback : e.floatAt(0);
        }

        String s(int tag, String fallback) {
            SptParser.Item e = settings.get(tag);
            return e == null ? fallback : e.text();
        }

        SptCurve curve(int tag) {
            SptParser.Item e = settings.get(tag);
            return e == null ? null : SptCurve.parse(e.text());
        }
    }

    /**
     * The definition's levels, trunk first and leaves last, or null when the
     * blocks are malformed or fewer than two.
     */
    List<Level> levels() {
        // group blocks
        List<Map<Integer, SptParser.Item>> blocks = new ArrayList<>();
        Map<Integer, SptParser.Item> open = null;
        boolean malformed = false;
        for (SptParser.Item e : entries) {
            int tag = (int) e.tag();
            if (tag == LEVEL_OPEN) {
                if (open != null) { malformed = true; break; }
                open = new TreeMap<>();
            } else if (tag == LEVEL_CLOSE) {
                if (open == null) { malformed = true; break; }
                blocks.add(open);
                open = null;
            } else if (open != null && tag >= 6000 && tag <= 6017) {
                open.put(tag, e);
            }
        }
        if (malformed || blocks.size() < 2) return null;

        List<Level> out = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            Map<Integer, SptParser.Item> block = blocks.get(i);
            Level level = new Level();
            level.isLeaf = i == blocks.size() - 1;
            for (Map.Entry<Integer, SptParser.Item> en : block.entrySet()) {
                int tag = en.getKey();
                if (tag != GEN_FIRST && tag != GEN_LAST && tag != GEN_FREQ) {
                    level.settings.put(tag, en.getValue());
                }
            }
            if (i > 0) {
                // this level's generation triple lives in the previous block
                Map<Integer, SptParser.Item> before = blocks.get(i - 1);
                SptParser.Item f = before.get(GEN_FIRST), l = before.get(GEN_LAST), q = before.get(GEN_FREQ);
                if (f != null) level.genFirst = f.floatAt(0);
                if (l != null) level.genLast = l.floatAt(0);
                if (q != null) level.genFrequency = q.floatAt(0);
            }
            out.add(level);
        }
        return out;
    }


    /** Flare records: runs of consecutive tags 16002..16012, a new record starting
     * at each repeated 16002, in file order. Record order follows the levels. */
    List<Map<Integer, SptParser.Item>> flareRecords() {
        List<Map<Integer, SptParser.Item>> out = new ArrayList<>();
        Map<Integer, SptParser.Item> open = null;
        for (SptParser.Item e : entries) {
            int tag = (int) e.tag();
            if (tag >= 16002 && tag <= 16013) {
                if (open == null || (tag == 16002 && open.containsKey(16002))) {
                    if (open != null) out.add(open);
                    open = new TreeMap<>();
                }
                open.put(tag, e);
            }
        }
        if (open != null) out.add(open);
        return out;
    }

    /** Section-spacing exponents from the repeated flare records, in level order. */
    List<Float> levelSpacings() {
        List<Float> out = new ArrayList<>();
        boolean open = false;
        for (SptParser.Item e : entries) {
            if (e.tag() == 16000) open = true;
            else if (e.tag() == 16001) open = false;
            else if (open && e.tag() == 16002) out.add(e.floatAt(0));
        }
        return out;
    }

    /** The frond component entries (tags 13000-14999) as a tag->item map. */
    Map<Integer, SptParser.Item> frondEntries() {
        Map<Integer, SptParser.Item> out = new TreeMap<>();
        for (SptParser.Item e : entries) {
            if (e.tag() >= 13000 && e.tag() <= 14999) out.put((int) e.tag(), e);
        }
        return out;
    }
}
