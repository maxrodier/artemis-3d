package ca.artemis.vulkan.api.context;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.List;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkQueue;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.selector.QueueFamilySelection;

/**
 * Logical Vulkan device and the queues assigned to graphics, presentation, and transfer work.
 * <p>
 * Only queue families required by the selection result are created. If two roles share a family, their exposed queue
 * objects may refer to the same underlying Vulkan queue. Queue use must still be externally synchronized according to
 * Vulkan threading rules.
 */
public class VulkanDevice extends NativeResource {

    private final VkDevice handle;
    private final VkQueue graphicsQueue;
    private final VkQueue presentQueue;
    private final VkQueue transferQueue;
    private final int graphicsQueueFamilyIndex;
    private final int presentQueueFamilyIndex;
    private final int transferQueueFamilyIndex;
    private final int maxPushConstantsSize;

    /**
     * Creates a logical device from a validated device-selection result.
     *
     * @param selection selected physical device, queue families, extensions, and feature requirements
     * @throws ca.artemis.vulkan.api.error.VulkanException if logical-device creation fails
     */
    public VulkanDevice(DeviceSelection selection) {
        this.handle = createHandle(selection);
        this.maxPushConstantsSize = selection.getPhysicalDevice().getProperties().limits().maxPushConstantsSize();
        QueueFamilySelection queueFamilies = selection.getQueueFamilySelection();
        this.graphicsQueueFamilyIndex = queueFamilies.getGraphicsQueueFamilyIndex();
        this.presentQueueFamilyIndex = queueFamilies.getPresentQueueFamilyIndex();
        this.transferQueueFamilyIndex = queueFamilies.getTransferQueueFamilyIndex();
        this.graphicsQueue = createQueue(this.handle, graphicsQueueFamilyIndex);
        this.presentQueue = presentQueueFamilyIndex == graphicsQueueFamilyIndex
            ? graphicsQueue
            : createQueue(this.handle, presentQueueFamilyIndex);
        if(transferQueueFamilyIndex == graphicsQueueFamilyIndex) {
            this.transferQueue = graphicsQueue;
        } else if(transferQueueFamilyIndex == presentQueueFamilyIndex) {
            this.transferQueue = presentQueue;
        } else {
            this.transferQueue = createQueue(this.handle, transferQueueFamilyIndex);
        }
    }

    /**
     * Destroys the logical device. The device must be idle and all device-derived resources must already be closed.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyDevice(handle, null);
    }

    public VkDevice getHandle() {
        requireOpen();
        return handle;
    }

    public VkQueue getGraphicsQueue() {
        requireOpen();
        return graphicsQueue;
    }

    public VkQueue getPresentQueue() {
        requireOpen();
        return presentQueue;
    }

    public VkQueue getTransferQueue() {
        requireOpen();
        return transferQueue;
    }

    public int getGraphicsQueueFamilyIndex() {
        requireOpen();
        return graphicsQueueFamilyIndex;
    }

    public int getPresentQueueFamilyIndex() {
        requireOpen();
        return presentQueueFamilyIndex;
    }

    public int getTransferQueueFamilyIndex() {
        requireOpen();
        return transferQueueFamilyIndex;
    }

    /**
     * Returns the physical-device maximum total push-constant range size in bytes.
     *
     * @return maximum push-constant size
     */
    public int getMaxPushConstantsSize() {
        requireOpen();
        return maxPushConstantsSize;
    }

    private static VkDevice createHandle(DeviceSelection selection) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            List<Integer> queueFamilyIndices = selection.getQueueFamilySelection().uniqueFamilyIndices();
            VkDeviceQueueCreateInfo.Buffer pQueueCreateInfos = VkDeviceQueueCreateInfo.calloc(queueFamilyIndices.size(), stack);
            for(int i = 0; i < queueFamilyIndices.size(); i++) {
                FloatBuffer pQueuePriority = stack.callocFloat(1);
                pQueuePriority.put(0, 1.0f);
                pQueueCreateInfos.get(i)
                    .sType(VK11.VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                    .flags(0)
                    .queueFamilyIndex(queueFamilyIndices.get(i))
                    .pQueuePriorities(pQueuePriority);
            }

            PointerBuffer ppEnabledExtensionNames = null;
            if(!selection.getEnabledExtensions().isEmpty()) {
                ppEnabledExtensionNames = stack.callocPointer(selection.getEnabledExtensions().size());
                for(String extensionName : selection.getEnabledExtensions()) {
                    ByteBuffer pExtensionName = stack.UTF8(extensionName);
                    ppEnabledExtensionNames.put(pExtensionName);
                }
                ppEnabledExtensionNames.flip();
            }

            VulkanDeviceFeatures enabledFeatures = VulkanDeviceFeatures.writable(stack);
            for(VulkanDeviceFeatureRequirement featureRequirement : selection.getFeatureRequirements()) {
                featureRequirement.enable(enabledFeatures);
            }

            VkDeviceCreateInfo pCreateInfo = VkDeviceCreateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                .pNext(enabledFeatures.address())
                .flags(0)
                .pQueueCreateInfos(pQueueCreateInfos)
                .ppEnabledExtensionNames(ppEnabledExtensionNames);

            PointerBuffer pDevice = stack.callocPointer(1);
            int result = VK11.vkCreateDevice(selection.getPhysicalDevice().getHandle(), pCreateInfo, null, pDevice);
            VulkanResult.check(result, "create logical device");
            return new VkDevice(pDevice.get(0), selection.getPhysicalDevice().getHandle(), pCreateInfo);
        }
    }

    private static VkQueue createQueue(VkDevice handle, int queueFamilyIndex) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pQueue = stack.callocPointer(1);
            VK11.vkGetDeviceQueue(handle, queueFamilyIndex, 0, pQueue);
            return new VkQueue(pQueue.get(0), handle);
        }
    }
}
