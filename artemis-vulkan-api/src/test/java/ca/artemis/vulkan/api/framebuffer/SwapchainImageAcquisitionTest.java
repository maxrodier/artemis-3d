package ca.artemis.vulkan.api.framebuffer;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SwapchainImageAcquisitionTest {

    @Test
    void acquiredAndSuboptimalOutcomesContainImageIndices() {
        assertTrue(new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.ACQUIRED, 0).hasImage());
        assertTrue(new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.SUBOPTIMAL, 2).hasImage());
        assertTrue(new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.SUBOPTIMAL, 2).isSuboptimal());
    }

    @Test
    void nonImageOutcomesUseNegativeOneImageIndex() {
        assertFalse(new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.TIMEOUT, -1).hasImage());
        assertFalse(new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.NOT_READY, -1).hasImage());
        assertTrue(new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.OUT_OF_DATE, -1).isOutOfDate());
    }

    @Test
    void imageIndexShapeIsValidated() {
        assertThrows(IllegalArgumentException.class,
            () -> new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.ACQUIRED, -1));
        assertThrows(IllegalArgumentException.class,
            () -> new SwapchainImageAcquisition(SwapchainImageAcquisition.Status.TIMEOUT, 0));
        assertThrows(IllegalArgumentException.class,
            () -> new SwapchainImageAcquisition(null, -1));
    }
}
