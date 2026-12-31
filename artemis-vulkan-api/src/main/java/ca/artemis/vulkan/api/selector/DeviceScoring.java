package ca.artemis.vulkan.api.selector;

import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;

/**
 * Pure scoring policy for physical-device selection.
 */
public final class DeviceScoring {

    private DeviceScoring() {
    }

    public static boolean supportsVulkan12(int apiVersion) {
        return apiVersion >= VK12.VK_API_VERSION_1_2;
    }

    public static int score(int deviceType, Integer preferredDeviceType, boolean sameGraphicsPresentFamily, boolean dedicatedTransferFamily) {
        int score = switch(deviceType) {
            case VK11.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU -> 1000;
            case VK11.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU -> 600;
            case VK11.VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU -> 300;
            case VK11.VK_PHYSICAL_DEVICE_TYPE_CPU -> 100;
            default -> 0;
        };
        if(preferredDeviceType != null && preferredDeviceType == deviceType) {
            score += 250;
        }
        if(sameGraphicsPresentFamily) {
            score += 25;
        }
        if(dedicatedTransferFamily) {
            score += 10;
        }
        return score;
    }
}
