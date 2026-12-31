package ca.artemis.vulkan.api.context;

import ca.artemis.vulkan.api.selector.QueueFamilySelection;

import java.util.List;
import java.util.Set;

/**
 * Complete result of physical-device selection.
 * <p>
 * Contains the selected device, queue-family assignments, extensions that should be enabled, and feature
 * requirements that should be applied during logical-device creation.
 */
public final class DeviceSelection {

    private final VulkanPhysicalDevice physicalDevice;
    private final QueueFamilySelection queueFamilySelection;
    private final Set<String> enabledExtensions;
    private final List<VulkanDeviceFeatureRequirement> featureRequirements;

    public DeviceSelection(VulkanPhysicalDevice physicalDevice, QueueFamilySelection queueFamilySelection, Set<String> enabledExtensions, List<VulkanDeviceFeatureRequirement> featureRequirements) {
        this.physicalDevice = physicalDevice;
        this.queueFamilySelection = queueFamilySelection;
        this.enabledExtensions = Set.copyOf(enabledExtensions);
        this.featureRequirements = List.copyOf(featureRequirements);
    }

    public VulkanPhysicalDevice getPhysicalDevice() {
        return physicalDevice;
    }

    public QueueFamilySelection getQueueFamilySelection() {
        return queueFamilySelection;
    }

    public Set<String> getEnabledExtensions() {
        return enabledExtensions;
    }

    public List<VulkanDeviceFeatureRequirement> getFeatureRequirements() {
        return featureRequirements;
    }

    public int getGraphicsQueueFamilyIndex() {
        return queueFamilySelection.getGraphicsQueueFamilyIndex();
    }

    public int getPresentQueueFamilyIndex() {
        return queueFamilySelection.getPresentQueueFamilyIndex();
    }

    public int getTransferQueueFamilyIndex() {
        return queueFamilySelection.getTransferQueueFamilyIndex();
    }
}
