package ca.artemis.vulkan.api.selector;

import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK11;

/**
 * Pure surface-format selection policy.
 */
public final class SurfaceFormatSelector {

    private SurfaceFormatSelector() {
    }

    /**
     * Selected surface format and color space.
     *
     * @param format Vulkan color format
     * @param colorSpace Vulkan color space
     */
    public record SurfaceFormat(int format, int colorSpace) {
    }

    /**
     * Selects the preferred sRGB format when available. A single undefined input format means the surface has no
     * preferred format, so the application chooses the preferred sRGB format with the surface-provided color space.
     *
     * @param formats available format/color-space pairs
     * @return selected format/color-space pair
     */
    public static SurfaceFormat select(SurfaceFormat[] formats) {
        if(formats == null || formats.length == 0) {
            throw new IllegalArgumentException("Surface formats must not be empty");
        }
        for(SurfaceFormat format : formats) {
            if(format.format() == VK11.VK_FORMAT_B8G8R8A8_SRGB && format.colorSpace() == KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) {
                return format;
            }
        }
        SurfaceFormat first = formats[0];
        if(first.format() == VK11.VK_FORMAT_UNDEFINED) {
            return new SurfaceFormat(VK11.VK_FORMAT_B8G8R8A8_SRGB, first.colorSpace());
        }
        return first;
    }
}
