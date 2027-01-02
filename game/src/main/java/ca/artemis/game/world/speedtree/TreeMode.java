package ca.artemis.game.world.speedtree;

import java.util.Locale;

/** Tree pipeline selected by -Dartemis.trees=legacy|exact|exactv2. */
public enum TreeMode {
    LEGACY,
    /** Reverse-engineered generator, each mesh LOD rebuilt with SpeedTree's own rules. */
    EXACT,
    /** Exact LOD0; lower levels and the impostor card are derived from it. */
    EXACTV2;

    public static TreeMode current() {
        return valueOf(System.getProperty("artemis.trees", "legacy").toUpperCase(Locale.ROOT));
    }
}
