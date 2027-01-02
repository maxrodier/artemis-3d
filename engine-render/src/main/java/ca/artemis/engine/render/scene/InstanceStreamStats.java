package ca.artemis.engine.render.scene;

/** Occupancy snapshot for one bounded per-frame instance stream. */
public record InstanceStreamStats(int used, int capacity, int overflow, boolean saturated) {

    public static InstanceStreamStats empty() {
        return new InstanceStreamStats(0, 0, 0, false);
    }
}
