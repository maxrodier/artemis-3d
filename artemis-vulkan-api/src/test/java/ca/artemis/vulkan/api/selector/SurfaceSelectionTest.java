package ca.artemis.vulkan.api.selector;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.selector.SurfaceFormatSelector.SurfaceFormat;

class SurfaceSelectionTest {

    @Test
    void undefinedSurfaceFormatSelectsPreferredApplicationFormat() {
        SurfaceFormat selected = SurfaceFormatSelector.select(new SurfaceFormat[] {
            new SurfaceFormat(VK11.VK_FORMAT_UNDEFINED, KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
        });
        assertEquals(VK11.VK_FORMAT_B8G8R8A8_SRGB, selected.format());
        assertEquals(KHRSurface.VK_COLOR_SPACE_SRGB_NONLINEAR_KHR, selected.colorSpace());
    }

    @Test
    void presentModeFallsBackToFifo() {
        assertEquals(
            KHRSurface.VK_PRESENT_MODE_FIFO_KHR,
            PresentModeSelector.select(new int[] { KHRSurface.VK_PRESENT_MODE_FIFO_KHR }, KHRSurface.VK_PRESENT_MODE_MAILBOX_KHR)
        );
    }

    @Test
    void compositeAlphaUsesSupportedFallback() {
        assertEquals(
            KHRSurface.VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR,
            CompositeAlphaSelector.select(KHRSurface.VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR)
        );
    }

    @Test
    void undefinedCurrentExtentUsesClampedFramebufferExtent() {
        int[] extent = SurfaceExtentSelector.select(-1, -1, 2000, 50, 100, 100, 1600, 900);
        assertEquals(1600, extent[0]);
        assertEquals(100, extent[1]);
    }
}
