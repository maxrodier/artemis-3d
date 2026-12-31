package ca.artemis.vulkan.api.context;

import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.selector.DeviceSelector;
import ca.artemis.vulkan.api.selector.DeviceSelector.DeviceEvaluation;
import ca.artemis.vulkan.api.selector.QueueFamilySelection;

/**
 * Enumerates Vulkan physical devices and selects the best device satisfying explicit context requirements.
 * <p>
 * The enumeration data is released with {@link #close()}; callers must not use this manager after destruction.
 */
public class DeviceManager extends NativeResource {

    private final List<VulkanPhysicalDevice> physicalDevices;

    /**
     * Creates a manager and enumerates the physical devices visible to the supplied instance.
     *
     * @param instance the Vulkan instance used for device enumeration
     * @param surface the surface used to query presentation-oriented device properties
     * @throws IllegalStateException if no physical devices are available
     * @throws ca.artemis.vulkan.api.error.VulkanException if device enumeration fails
     */
    public DeviceManager(VulkanInstance instance, VulkanSurface surface) {
        List<VulkanPhysicalDevice> createdDevices = new ArrayList<>();
        try(MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pPhysicalDeviceCount = stack.callocInt(1);
            VulkanResult.check(
                VK11.vkEnumeratePhysicalDevices(instance.getHandle(), pPhysicalDeviceCount, null),
                "count Vulkan physical devices"
            );
            if(pPhysicalDeviceCount.get(0) == 0) {
                throw new IllegalStateException("No Vulkan physical devices are available");
            }

            PointerBuffer pPhysicalDevices = stack.callocPointer(pPhysicalDeviceCount.get(0));
            VulkanResult.check(
                VK11.vkEnumeratePhysicalDevices(instance.getHandle(), pPhysicalDeviceCount, pPhysicalDevices),
                "enumerate Vulkan physical devices"
            );

            try {
                for(int i = 0; i < pPhysicalDeviceCount.get(0); i++) {
                    createdDevices.add(new VulkanPhysicalDevice(instance, surface, pPhysicalDevices.get(i)));
                }
            } catch(RuntimeException | Error e) {
                for(VulkanPhysicalDevice physicalDevice : createdDevices) {
                    physicalDevice.close();
                }
                throw e;
            }
        }
        this.physicalDevices = createdDevices;
    }

    /**
     * Releases native memory owned by the enumerated physical-device descriptions.
     */
    @Override
    protected void closeResource() {
        for(VulkanPhysicalDevice physicalDevice : physicalDevices) {
            physicalDevice.close();
        }
    }

    /**
     * Selects a device using the default windowed context configuration.
     *
     * @return the selected device and queue/extension/feature decisions
     */
    public DeviceSelection selectPhysicalDevice() {
        requireOpen();
        return selectPhysicalDevice(VulkanContextConfiguration.builder().build());
    }

    /**
     * Selects the highest-scoring physical device satisfying Vulkan 1.2, queue, extension, feature, and debug-name requirements.
     *
     * @param configuration immutable context configuration
     * @return the selected device and queue/extension/feature decisions
     * @throws IllegalStateException if no enumerated device satisfies the requirements
     */
    public DeviceSelection selectPhysicalDevice(VulkanContextConfiguration configuration) {
        requireOpen();
        DeviceSelection bestSelection = null;
        int bestScore = -1;
        List<String> rejectionReasons = new ArrayList<>();

        for(VulkanPhysicalDevice physicalDevice : physicalDevices) {
            DeviceEvaluation evaluation = DeviceSelector.evaluate(physicalDevice, configuration);
            if(evaluation.selection() != null && evaluation.score() > bestScore) {
                bestSelection = evaluation.selection();
                bestScore = evaluation.score();
            }
            if(evaluation.rejectionReason() != null) {
                rejectionReasons.add(evaluation.rejectionReason());
            }
        }

        if(bestSelection == null) {
            String details = rejectionReasons.isEmpty() ? "no devices were evaluated" : String.join("; ", rejectionReasons);
            throw new IllegalStateException("No suitable Vulkan physical device found: " + details);
        }
        return bestSelection;
    }



}
