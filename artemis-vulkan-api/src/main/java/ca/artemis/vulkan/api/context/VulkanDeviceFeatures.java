package ca.artemis.vulkan.api.context;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan11Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;

import ca.artemis.vulkan.api.lifecycle.NativeResource;

/**
 * Core, Vulkan 1.1, and Vulkan 1.2 physical-device feature structures connected in one feature chain.
 * <p>
 * Instances returned by {@link #query(VkPhysicalDevice)} own native memory and must be destroyed. Instances returned
 * by {@link #writable(MemoryStack)} are temporary stack-backed enable structures used during logical-device creation.
 */
public final class VulkanDeviceFeatures extends NativeResource {

    private final VkPhysicalDeviceFeatures2 features2;
    private final VkPhysicalDeviceVulkan11Features features11;
    private final VkPhysicalDeviceVulkan12Features features12;
    private final boolean ownsMemory;

    private VulkanDeviceFeatures(
        VkPhysicalDeviceFeatures2 features2,
        VkPhysicalDeviceVulkan11Features features11,
        VkPhysicalDeviceVulkan12Features features12,
        boolean ownsMemory
    ) {
        this.features2 = features2;
        this.features11 = features11;
        this.features12 = features12;
        this.ownsMemory = ownsMemory;
    }

    /**
     * Queries core, Vulkan 1.1, and Vulkan 1.2 feature support.
     *
     * @param physicalDevice physical device to query
     * @return owned native feature snapshot
     */
    public static VulkanDeviceFeatures query(VkPhysicalDevice physicalDevice) {
        VkPhysicalDeviceFeatures2 features2 = VkPhysicalDeviceFeatures2.calloc();
        VkPhysicalDeviceVulkan11Features features11 = VkPhysicalDeviceVulkan11Features.calloc();
        VkPhysicalDeviceVulkan12Features features12 = VkPhysicalDeviceVulkan12Features.calloc();
        try {
            initializeChain(features2, features11, features12);
            VK11.vkGetPhysicalDeviceFeatures2(physicalDevice, features2);
            return new VulkanDeviceFeatures(features2, features11, features12, true);
        } catch(RuntimeException | Error e) {
            features12.free();
            features11.free();
            features2.free();
            throw e;
        }
    }

    /**
     * Creates zero-initialized stack-backed feature structures suitable for enabling features during device creation.
     *
     * @param stack memory stack receiving the native structures
     * @return writable feature chain
     */
    public static VulkanDeviceFeatures writable(MemoryStack stack) {
        VkPhysicalDeviceFeatures2 features2 = VkPhysicalDeviceFeatures2.calloc(stack);
        VkPhysicalDeviceVulkan11Features features11 = VkPhysicalDeviceVulkan11Features.calloc(stack);
        VkPhysicalDeviceVulkan12Features features12 = VkPhysicalDeviceVulkan12Features.calloc(stack);
        initializeChain(features2, features11, features12);
        return new VulkanDeviceFeatures(features2, features11, features12, false);
    }

    private static void initializeChain(
        VkPhysicalDeviceFeatures2 features2,
        VkPhysicalDeviceVulkan11Features features11,
        VkPhysicalDeviceVulkan12Features features12
    ) {
        features12.sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES);
        features11
            .sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_1_FEATURES)
            .pNext(features12.address());
        features2
            .sType(VK11.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2)
            .pNext(features11.address());
    }

    /**
     * Frees the native memory owned by a queried feature snapshot.
     * <p>
     * Stack-backed writable instances do not own memory, so closing them is a no-op; their memory is released with
     * their owning {@link MemoryStack}.
     */
    @Override
    protected void closeResource() {
        if(!ownsMemory) {
            return;
        }
        features12.free();
        features11.free();
        features2.free();
    }

    /**
     * Returns the address of the root feature-chain structure for use in a device create-info pNext chain.
     *
     * @return root feature-chain address
     */
    public long address() {
        requireOpen();
        return features2.address();
    }

    public VkPhysicalDeviceFeatures getCoreFeatures() {
        requireOpen();
        return features2.features();
    }

    public VkPhysicalDeviceVulkan11Features getVulkan11Features() {
        requireOpen();
        return features11;
    }

    public VkPhysicalDeviceVulkan12Features getVulkan12Features() {
        requireOpen();
        return features12;
    }
}
