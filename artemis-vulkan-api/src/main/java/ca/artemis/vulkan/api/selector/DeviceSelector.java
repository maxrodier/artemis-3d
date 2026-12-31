package ca.artemis.vulkan.api.selector;

import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;

import ca.artemis.vulkan.api.context.DeviceSelection;
import ca.artemis.vulkan.api.context.VulkanContextConfiguration;
import ca.artemis.vulkan.api.context.VulkanDeviceFeatureRequirement;
import ca.artemis.vulkan.api.context.VulkanPhysicalDevice;

/**
 * Pure physical-device suitability and scoring policy.
 * <p>
 * This class consumes already-queried physical-device snapshots. It performs no enumeration and owns no native memory.
 */
public final class DeviceSelector {

    private DeviceSelector() {
    }

    /**
     * Result of evaluating one physical device.
     *
     * @param selection selected-device decision, or null when rejected
     * @param score selection score, or -1 when rejected
     * @param rejectionReason human-readable rejection reason, or null when accepted
     */
    public record DeviceEvaluation(DeviceSelection selection, int score, String rejectionReason) {
    }

    /**
     * Evaluates one physical device against immutable context requirements.
     *
     * @param physicalDevice queried physical-device snapshot
     * @param configuration immutable context configuration
     * @return acceptance/score or rejection details
     */
    public static DeviceEvaluation evaluate(VulkanPhysicalDevice physicalDevice, VulkanContextConfiguration configuration) {
        String deviceName = physicalDevice.getDeviceName();

        if(!DeviceScoring.supportsVulkan12(physicalDevice.getProperties().apiVersion())) {
            return rejection(deviceName, "device does not support Vulkan 1.2");
        }
        if(configuration.getRequiredDeviceName() != null && !configuration.getRequiredDeviceName().equals(deviceName)) {
            return rejection(deviceName, "device name does not match required debugging override");
        }

        Optional<QueueFamilySelection> queueSelection = QueueFamilySelection.select(physicalDevice.getQueueFamilies());
        if(queueSelection.isEmpty()) {
            return rejection(deviceName, "no queue-family combination supports graphics and presentation");
        }

        Set<String> missingExtensions = new LinkedHashSet<>(configuration.getRequiredDeviceExtensions());
        missingExtensions.removeAll(physicalDevice.getDeviceExtensions());
        if(!missingExtensions.isEmpty()) {
            return rejection(deviceName, "missing required device extensions " + missingExtensions);
        }

        for(VulkanDeviceFeatureRequirement featureRequirement : configuration.getFeatureRequirements()) {
            if(!featureRequirement.isSupported(physicalDevice.getFeatures())) {
                return rejection(deviceName, "missing required device feature " + featureRequirement.getName());
            }
        }

        Set<String> enabledExtensions = new LinkedHashSet<>(configuration.getRequiredDeviceExtensions());
        for(String optionalExtension : configuration.getOptionalDeviceExtensions()) {
            if(physicalDevice.getDeviceExtensions().contains(optionalExtension)) {
                enabledExtensions.add(optionalExtension);
            }
        }

        QueueFamilySelection queues = queueSelection.get();
        int score = DeviceScoring.score(
            physicalDevice.getProperties().deviceType(),
            configuration.getPreferredDeviceType(),
            queues.usesSameGraphicsPresentQueueFamily(),
            queues.usesDedicatedTransferQueueFamily()
        );
        DeviceSelection selection = new DeviceSelection(
            physicalDevice,
            queues,
            enabledExtensions,
            configuration.getFeatureRequirements()
        );
        return new DeviceEvaluation(selection, score, null);
    }

    private static DeviceEvaluation rejection(String deviceName, String reason) {
        return new DeviceEvaluation(null, -1, deviceName + ": " + reason);
    }
}
