package ca.artemis.debug;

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
    boolean renderingSuspended
) {

    public static DebugRenderStats empty() {
        return new DebugRenderStats(0, 0, 0, 0, 0, 0, 0, false);
    }
}
