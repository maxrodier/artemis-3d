package ca.artemis.vulkan.api.context;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkExtensionProperties;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;
import org.lwjgl.vulkan.VkQueueFamilyProperties;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;

/**
 * Snapshot of properties, features, memory properties, extensions, and queue families for one physical device.
 * <p>
 * The wrapper owns native copies of the queried structures. {@link #close()} releases those copies; it does not
 * destroy the physical device, because physical devices are owned by the Vulkan instance.
 */
public class VulkanPhysicalDevice extends NativeResource {

    private final VkPhysicalDevice physicalDevice;
    private final VkPhysicalDeviceMemoryProperties physicalDeviceMemoryProperties;
    private final VkPhysicalDeviceProperties physicalDeviceProperties;
    private final VulkanDeviceFeatures physicalDeviceFeatures;
    private final List<QueueFamily> queueFamilies;
    private final Set<String> deviceExtensions;

    /**
     * Queries and stores the properties of a physical device.
     *
     * @param instance Vulkan instance that enumerated the device
     * @param surface surface used when querying presentation support
     * @param physicalDevice native physical-device handle
     * @throws ca.artemis.vulkan.api.error.VulkanException if a required query fails
     */
    public VulkanPhysicalDevice(VulkanInstance instance, VulkanSurface surface, long physicalDevice) {
        this.physicalDevice = new VkPhysicalDevice(physicalDevice, instance.getHandle());

        VkPhysicalDeviceMemoryProperties memoryProperties = null;
        VkPhysicalDeviceProperties properties = null;
        VulkanDeviceFeatures features = null;
        try {
            List<QueueFamily> fetchedQueueFamilies = QueueFamily.queryQueueFamilies(surface, this.physicalDevice);
            Set<String> fetchedExtensions = queryDeviceExtensions(this.physicalDevice);
            memoryProperties = VkPhysicalDeviceMemoryProperties.calloc();
            properties = VkPhysicalDeviceProperties.calloc();
            features = VulkanDeviceFeatures.query(this.physicalDevice);

            VK11.vkGetPhysicalDeviceMemoryProperties(this.physicalDevice, memoryProperties);
            VK11.vkGetPhysicalDeviceProperties(this.physicalDevice, properties);

            this.queueFamilies = List.copyOf(fetchedQueueFamilies);
            this.deviceExtensions = Set.copyOf(fetchedExtensions);
            this.physicalDeviceMemoryProperties = memoryProperties;
            this.physicalDeviceProperties = properties;
            this.physicalDeviceFeatures = features;
        } catch(RuntimeException | Error e) {
            if(features != null) {
                features.close();
            }
            if(properties != null) {
                properties.free();
            }
            if(memoryProperties != null) {
                memoryProperties.free();
            }
            throw e;
        }
    }

    /**
     * Frees the native memory used by this device description. This does not destroy the physical device, which is
     * owned by the Vulkan instance.
     */
    @Override
    protected void closeResource() {
        physicalDeviceFeatures.close();
        physicalDeviceProperties.free();
        physicalDeviceMemoryProperties.free();
    }

    public VkPhysicalDevice getHandle() {
        requireOpen();
        return physicalDevice;
    }

    public VkPhysicalDeviceMemoryProperties getMemoryProperties() {
        requireOpen();
        return physicalDeviceMemoryProperties;
    }

    public VkPhysicalDeviceProperties getProperties() {
        requireOpen();
        return physicalDeviceProperties;
    }

    /**
     * Returns the queried core/Vulkan 1.1/Vulkan 1.2 feature chain.
     *
     * @return physical-device feature snapshot
     */
    public VulkanDeviceFeatures getFeatures() {
        requireOpen();
        return physicalDeviceFeatures;
    }

    public List<QueueFamily> getQueueFamilies() {
        requireOpen();
        return queueFamilies;
    }

    /**
     * Returns the extension names exposed by this physical device.
     *
     * @return immutable device-extension names
     */
    public Set<String> getDeviceExtensions() {
        requireOpen();
        return deviceExtensions;
    }

    public String getDeviceName() {
        requireOpen();
        return physicalDeviceProperties.deviceNameString();
    }

    private static Set<String> queryDeviceExtensions(VkPhysicalDevice physicalDevice) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pExtensionCount = stack.callocInt(1);
            VulkanResult.check(
                VK11.vkEnumerateDeviceExtensionProperties(physicalDevice, (ByteBuffer)null, pExtensionCount, null),
                "count physical-device extensions"
            );
            if(pExtensionCount.get(0) == 0) {
                return Set.of();
            }

            VkExtensionProperties.Buffer pExtensions = VkExtensionProperties.calloc(pExtensionCount.get(0), stack);
            VulkanResult.check(
                VK11.vkEnumerateDeviceExtensionProperties(physicalDevice, (ByteBuffer)null, pExtensionCount, pExtensions),
                "enumerate physical-device extensions"
            );

            Set<String> extensions = new LinkedHashSet<>();
            for(int i = 0; i < pExtensionCount.get(0); i++) {
                extensions.add(pExtensions.get(i).extensionNameString());
            }
            return extensions;
        }
    }

    /**
     * Description of one queue family and its relation to graphics, compute, transfer, and presentation work.
     */
    public static class QueueFamily {

        private final int index;
        private final int count;
        private final int flags;
        private final boolean presentationSupported;

        /**
         * Creates a queue-family description from independent values.
         *
         * @param index queue-family index
         * @param count number of queues in the family
         * @param flags Vulkan queue capability flags
         * @param presentationSupported whether the family supports presentation to the queried surface
         */
        public QueueFamily(int index, int count, int flags, boolean presentationSupported) {
            this.index = index;
            this.count = count;
            this.flags = flags;
            this.presentationSupported = presentationSupported;
        }

        public QueueFamily(int index, VkQueueFamilyProperties properties, int supportPresentation) {
            this(index, properties.queueCount(), properties.queueFlags(), supportPresentation == VK11.VK_TRUE);
        }

        public int getIndex() {
            return index;
        }

        public int getCount() {
            return count;
        }

        public int getFlags() {
            return flags;
        }

        public boolean supportsPresentation() {
            return presentationSupported;
        }

        static List<QueueFamily> queryQueueFamilies(VulkanSurface surface, VkPhysicalDevice physicalDevice) {
            try(MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer pQueueFamilyPropertyCount = stack.callocInt(1);
                VK11.vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, pQueueFamilyPropertyCount, null);

                VkQueueFamilyProperties.Buffer pQueueFamilyProperties = VkQueueFamilyProperties.calloc(pQueueFamilyPropertyCount.get(0), stack);
                VK11.vkGetPhysicalDeviceQueueFamilyProperties(physicalDevice, pQueueFamilyPropertyCount, pQueueFamilyProperties);

                IntBuffer pSupportPresentation = stack.callocInt(1);
                List<QueueFamily> queueFamilies = new ArrayList<>();
                for(int i = 0; i < pQueueFamilyPropertyCount.get(0); i++) {
                    int error = KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR(physicalDevice, i, surface.getHandle(), pSupportPresentation);
                    VulkanResult.check(error, "query physical device surface support");
                    queueFamilies.add(new QueueFamily(i, pQueueFamilyProperties.get(i), pSupportPresentation.get(0)));
                }
                return queueFamilies;
            }
        }
    }
}
