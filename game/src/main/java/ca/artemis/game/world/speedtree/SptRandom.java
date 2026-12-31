package ca.artemis.game.world.speedtree;

/**
 * Repeatable random numbers keyed by a branch's path. Nothing keeps running
 * state: a value is a function of the variant seed, the path of child indices,
 * what the value is for, and a step number — so generation order cannot matter.
 * SplitMix64 mixing.
 */
final class SptRandom {

    enum Use {
        SIZE, LENGTH, RADIUS, START_ANGLE, GRAVITY, DISTURBANCE_SIZE, DISTURBANCE_DIRECTION,
        ATTACH, AZIMUTH, AZIMUTH_OFFSET, BARK_OFFSET, FLARE_ANGLE, FLARE_INFLUENCE,
        FLARE_DISTANCE, FLARE_LENGTH, LEAF_MAP, LEAF_DISTANCE, LEAF_TILT, LEAF_SPIN
    }

    private static long mix(long value) {
        long z = value + 0x9E3779B97F4A7C15L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** The random stream of one branch, or of the variant as a whole. */
    record Stream(long state) {
        static Stream variant(long seed) {
            return new Stream(mix(seed));
        }

        /** The stream of child index of this branch. */
        Stream child(long index) {
            return new Stream(mix(state ^ mix(index + 1)));
        }

        /** A value in 0 <= v < 1. */
        float unit(Use what, int step) {
            long slot = ((long) what.ordinal() << 32) | (step & 0xffffffffL);
            // 24 bits: every result exact in an f32 and below 1
            return (mix(state ^ mix(slot)) >>> 40) / (float) (1 << 24);
        }

        /** A value in -1 <= v < 1. */
        float signed(Use what, int step) {
            return unit(what, step) * 2f - 1f;
        }
    }
}
