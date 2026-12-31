package ca.artemis.vulkan.api.context;

import ca.artemis.vulkan.api.selector.DeviceScoring;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;

class DeviceScoringTest {

    @Test
    void vulkan12BaselineUsesEncodedVersion() {
        assertTrue(DeviceScoring.supportsVulkan12(VK12.VK_API_VERSION_1_2));
        assertFalse(DeviceScoring.supportsVulkan12(VK11.VK_API_VERSION_1_1));
    }

    @Test
    void discreteGpuScoresAboveIntegratedGpu() {
        int discrete = DeviceScoring.score(VK11.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, null, false, false);
        int integrated = DeviceScoring.score(VK11.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, null, false, false);

        assertTrue(discrete > integrated);
    }

    @Test
    void preferredTypeAndSimplerQueueLayoutIncreaseScore() {
        int plain = DeviceScoring.score(VK11.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, null, false, false);
        int preferred = DeviceScoring.score(VK11.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU,
            VK11.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, true, true);

        assertTrue(preferred > plain);
    }
}
