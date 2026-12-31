package ca.artemis.vulkan.api.selector;

/**
 * Pure surface-extent selection policy.
 */
public final class SurfaceExtentSelector {

    private SurfaceExtentSelector() {
    }

    /**
     * Uses the current surface extent when defined, otherwise clamps the framebuffer extent into the supported range.
     */
    public static int[] select(
        int currentWidth,
        int currentHeight,
        int framebufferWidth,
        int framebufferHeight,
        int minWidth,
        int minHeight,
        int maxWidth,
        int maxHeight
    ) {
        if(currentWidth != -1) {
            return new int[] { currentWidth, currentHeight };
        }
        return new int[] {
            clamp(framebufferWidth, minWidth, maxWidth),
            clamp(framebufferHeight, minHeight, maxHeight)
        };
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }
}
