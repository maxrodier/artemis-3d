package ca.artemis.debug;

import java.util.List;

/**
 * Immutable renderer statistics snapshot safe to publish to debug-control threads.
 */
public record DebugRenderStats(
    long renderedFrames,
    long acquiredImages,
    long successfulPresents,
    long acquireTimeouts,
    long swapchainRecreations,
    int width,
    int height,
    boolean renderingSuspended,
    InstanceStreamStats visibleInstanceStream,
    List<InstanceStreamStats> shadowInstanceStreams
) {

    /** Compatibility constructor for renderers that do not use bounded instance streams. */
    public DebugRenderStats(long renderedFrames, long acquiredImages, long successfulPresents, long acquireTimeouts,
            long swapchainRecreations, int width, int height, boolean renderingSuspended) {
        this(renderedFrames, acquiredImages, successfulPresents, acquireTimeouts, swapchainRecreations,
            width, height, renderingSuspended, InstanceStreamStats.empty(), List.of());
    }

    public DebugRenderStats {
        shadowInstanceStreams = shadowInstanceStreams == null ? List.of() : List.copyOf(shadowInstanceStreams);
        visibleInstanceStream = visibleInstanceStream == null ? InstanceStreamStats.empty() : visibleInstanceStream;
    }

    public static DebugRenderStats empty() {
        return new DebugRenderStats(0, 0, 0, 0, 0, 0, 0, false);
    }

    /** Occupancy snapshot for one bounded per-frame instance stream. */
    public record InstanceStreamStats(int used, int capacity, int overflow, boolean saturated) {
        public static InstanceStreamStats empty() {
            return new InstanceStreamStats(0, 0, 0, false);
        }
    }
}
