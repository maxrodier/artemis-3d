package ca.artemis.vulkan.api.selector;

import org.lwjgl.vulkan.KHRSurface;

/**
 * Pure present-mode selection policy.
 */
public final class PresentModeSelector {

    private PresentModeSelector() {
    }

    /**
     * Selects the preferred mode when supported and otherwise falls back to mandatory FIFO.
     *
     * @param availableModes surface-supported present modes
     * @param preferredMode preferred present mode
     * @return selected present mode
     */
    public static int select(int[] availableModes, int preferredMode) {
        if(availableModes == null || availableModes.length == 0) {
            throw new IllegalArgumentException("Surface present modes must not be empty");
        }
        for(int mode : availableModes) {
            if(mode == preferredMode) {
                return mode;
            }
        }
        return KHRSurface.VK_PRESENT_MODE_FIFO_KHR;
    }
}
