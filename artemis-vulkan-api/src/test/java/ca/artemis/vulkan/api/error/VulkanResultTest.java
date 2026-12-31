package ca.artemis.vulkan.api.error;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;

class VulkanResultTest {

    @Test
    void checkAcceptsSuccess() {
        assertDoesNotThrow(() -> VulkanResult.check(VK11.VK_SUCCESS, "test operation"));
    }

    @Test
    void checkThrowsVulkanExceptionForFailure() {
        VulkanException exception = assertThrows(VulkanException.class,
            () -> VulkanResult.check(VK11.VK_ERROR_INITIALIZATION_FAILED, "create test object"));

        assertEquals(VK11.VK_ERROR_INITIALIZATION_FAILED, exception.getResult());
        assertTrue(exception.getMessage().contains("create test object"));
        assertTrue(exception.getMessage().contains("VK_ERROR_INITIALIZATION_FAILED"));
    }

    @Test
    void checkOneOfAcceptsListedNonSuccessResults() {
        assertDoesNotThrow(() -> VulkanResult.checkOneOf(VK11.VK_TIMEOUT, "wait", VK11.VK_SUCCESS, VK11.VK_TIMEOUT));
    }

    @Test
    void checkOneOfRejectsUnlistedResults() {
        assertThrows(VulkanException.class,
            () -> VulkanResult.checkOneOf(VK11.VK_ERROR_DEVICE_LOST, "wait", VK11.VK_SUCCESS, VK11.VK_TIMEOUT));
    }
}
