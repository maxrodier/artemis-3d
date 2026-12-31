package ca.artemis.engine.vulkan.api.context;

import java.nio.ByteBuffer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkDeviceCreateInfo;
import org.lwjgl.vulkan.VkDeviceQueueCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures2;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan13Features;
import org.lwjgl.vulkan.VkQueue;

public class VulkanDevice {
    
    private final VkDevice handle;
    private final VkQueue graphicsQueue;
    private boolean dynamicRendering;
    private boolean synchronization2;
    private boolean timelineSemaphore;
    private boolean bufferDeviceAddress;
    private boolean descriptorIndexing;

    public VulkanDevice(VulkanPhysicalDevice physicalDevice) {
        this.handle = createHandle(physicalDevice);
        this.graphicsQueue = createGraphicsQueue(this.handle, physicalDevice);
        queryFeatureSupport(physicalDevice);
    }

    private void queryFeatureSupport(VulkanPhysicalDevice physicalDevice) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceVulkan13Features supported13 = VkPhysicalDeviceVulkan13Features.calloc(stack)
                .sType(VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES);
            VkPhysicalDeviceVulkan12Features supported12 = VkPhysicalDeviceVulkan12Features.calloc(stack)
                .sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES)
                .pNext(supported13.address());
            VkPhysicalDeviceFeatures2 supported2 = VkPhysicalDeviceFeatures2.calloc(stack)
                .sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2)
                .pNext(supported12.address());
            VK12.vkGetPhysicalDeviceFeatures2(physicalDevice.getHandle(), supported2);
            this.dynamicRendering = supported13.dynamicRendering();
            this.synchronization2 = supported13.synchronization2();
            this.timelineSemaphore = supported12.timelineSemaphore();
            this.bufferDeviceAddress = supported12.bufferDeviceAddress();
            this.descriptorIndexing = supported12.descriptorIndexing();
        }
    }

    public boolean hasDynamicRendering() {
        return dynamicRendering;
    }

    public boolean hasSynchronization2() {
        return synchronization2;
    }

    public boolean hasTimelineSemaphore() {
        return timelineSemaphore;
    }

    public boolean hasBufferDeviceAddress() {
        return bufferDeviceAddress;
    }

    public boolean hasDescriptorIndexing() {
        return descriptorIndexing;
    }

    public void destroy() {
        VK11.vkDestroyDevice(handle, null);
    }

    public VkDevice getHandle() {
        return handle;
    }

    public VkQueue getGraphicsQueue() {
        return graphicsQueue;
    }

    private static VkDevice createHandle(VulkanPhysicalDevice physicalDevice) {
    	try(MemoryStack stack = MemoryStack.stackPush()) {
            VkDeviceQueueCreateInfo.Buffer ppQueueCreateInfos = VkDeviceQueueCreateInfo.calloc(1, stack);
            ppQueueCreateInfos.get(0)
                .sType(VK11.VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO)
                .flags(0)
                .queueFamilyIndex(physicalDevice.getQueueFamilies().get(0).getIndex()) //TODO: Select right Queue family
                .pQueuePriorities(stack.callocFloat(1).put(1.0f).flip());
            
            ByteBuffer[] pEnabledExtensionNames = {
                stack.UTF8(KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME)
            };
            PointerBuffer ppEnabledExtensionNames = stack.callocPointer(pEnabledExtensionNames.length);
            for (ByteBuffer pEnabledExtensionName : pEnabledExtensionNames) {
            	ppEnabledExtensionNames.put(pEnabledExtensionName);
            }
            ppEnabledExtensionNames.flip();
            
            // Query Vulkan 1.2/1.3 feature support, then enable what is available.
            VkPhysicalDeviceVulkan13Features supported13 = VkPhysicalDeviceVulkan13Features.calloc(stack)
                .sType(VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES);
            VkPhysicalDeviceVulkan12Features supported12 = VkPhysicalDeviceVulkan12Features.calloc(stack)
                .sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES)
                .pNext(supported13.address());
            VkPhysicalDeviceFeatures2 supported2 = VkPhysicalDeviceFeatures2.calloc(stack)
                .sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2)
                .pNext(supported12.address());
            VK12.vkGetPhysicalDeviceFeatures2(physicalDevice.getHandle(), supported2);

            VkPhysicalDeviceVulkan13Features enabled13 = VkPhysicalDeviceVulkan13Features.calloc(stack)
                .sType(VK13.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_3_FEATURES)
                .dynamicRendering(supported13.dynamicRendering())
                .synchronization2(supported13.synchronization2());
            VkPhysicalDeviceVulkan12Features enabled12 = VkPhysicalDeviceVulkan12Features.calloc(stack)
                .sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_VULKAN_1_2_FEATURES)
                .pNext(enabled13.address())
                .timelineSemaphore(supported12.timelineSemaphore())
                .bufferDeviceAddress(supported12.bufferDeviceAddress())
                .descriptorIndexing(supported12.descriptorIndexing())
                .shaderSampledImageArrayNonUniformIndexing(supported12.shaderSampledImageArrayNonUniformIndexing())
                .runtimeDescriptorArray(supported12.runtimeDescriptorArray())
                .descriptorBindingPartiallyBound(supported12.descriptorBindingPartiallyBound())
                .descriptorBindingVariableDescriptorCount(supported12.descriptorBindingVariableDescriptorCount());
            VkPhysicalDeviceFeatures2 enabledFeatures2 = VkPhysicalDeviceFeatures2.calloc(stack)
                .sType(VK12.VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2)
                .pNext(enabled12.address())
                .features(physicalDevice.getFeatures());

            VkDeviceCreateInfo pCreateInfo = VkDeviceCreateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO)
                .flags(0)
                .pNext(enabledFeatures2.address())
                .pQueueCreateInfos(ppQueueCreateInfos)
                .ppEnabledExtensionNames(ppEnabledExtensionNames);
            
            PointerBuffer pDevice = stack.callocPointer(1);
            if(VK11.vkCreateDevice(physicalDevice.getHandle(), pCreateInfo, null, pDevice) != VK11.VK_SUCCESS) {
                throw new AssertionError("Failed to create logical device");
            }
            System.out.println("[device] dynamicRendering=" + supported13.dynamicRendering()
                + " synchronization2=" + supported13.synchronization2()
                + " timelineSemaphore=" + supported12.timelineSemaphore()
                + " bufferDeviceAddress=" + supported12.bufferDeviceAddress()
                + " descriptorIndexing=" + supported12.descriptorIndexing());
            VkDevice device = new VkDevice(pDevice.get(0), physicalDevice.getHandle(), pCreateInfo);
            return device;
    	}
    }

    private static VkQueue createGraphicsQueue(VkDevice handle, VulkanPhysicalDevice physicalDevice) {
    	try(MemoryStack stack = MemoryStack.stackPush()) {
	        PointerBuffer pGraphicsQueue = stack.callocPointer(1);
	        VK11.vkGetDeviceQueue(handle, physicalDevice.getQueueFamilies().get(0).getIndex(), 0, pGraphicsQueue);
	
	        return new VkQueue(pGraphicsQueue.get(0), handle);
    	}
    }
}