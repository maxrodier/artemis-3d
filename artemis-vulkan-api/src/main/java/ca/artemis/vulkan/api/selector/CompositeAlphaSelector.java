package ca.artemis.vulkan.api.selector;

import org.lwjgl.vulkan.KHRSurface;

/**
 * Pure composite-alpha selection policy.
 */
public final class CompositeAlphaSelector {

    private CompositeAlphaSelector() {
    }

    /**
     * Selects the first supported composite-alpha mode in a deterministic preference order.
     *
     * @param supportedCompositeAlpha surface-supported composite-alpha bitmask
     * @return one supported composite-alpha bit
     */
    public static int select(int supportedCompositeAlpha) {
        int[] preference = {
            KHRSurface.VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR,
            KHRSurface.VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR,
            KHRSurface.VK_COMPOSITE_ALPHA_POST_MULTIPLIED_BIT_KHR,
            KHRSurface.VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR
        };
        for(int candidate : preference) {
            if((supportedCompositeAlpha & candidate) != 0) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("Surface reports no supported composite-alpha mode");
    }
}
