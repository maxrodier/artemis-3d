package ca.artemis.vulkan.api.debug;

import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT;

import ca.artemis.vulkan.api.commands.CommandBuffer;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorPool;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.framebuffer.Swapchain;
import ca.artemis.vulkan.api.memory.TextureImage;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.vulkan.api.pipeline.ShaderModule;
import ca.artemis.vulkan.api.synchronization.VulkanFence;
import ca.artemis.vulkan.api.synchronization.VulkanSemaphore;

/**
 * Assigns Vulkan debug-utils names to device-owned objects.
 * <p>
 * Naming is a no-op when validation/debug-utils support was not enabled for the Vulkan instance. Names are diagnostic
 * metadata only and do not affect ownership or lifetime.
 */
public final class VulkanObjectNamer {

    private final VulkanDevice device;
    private final boolean enabled;

    public VulkanObjectNamer(VulkanDevice device, boolean enabled) {
        this.device = Objects.requireNonNull(device, "device");
        this.enabled = enabled;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void name(VulkanBuffer object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_BUFFER, object.getHandle(), name);
    }

    public void name(VulkanImage object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_IMAGE, object.getHandle(), name);
    }

    public void name(VulkanImageView object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_IMAGE_VIEW, object.getHandle(), name);
    }

    public void name(VulkanSampler object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_SAMPLER, object.getHandle(), name);
    }

    public void name(TextureImage object, String name) {
        name(object.getImage(), name + " image");
        name(object.getImageView(), name + " image view");
    }

    public void name(RenderPass object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_RENDER_PASS, object.getHandle(), name);
    }

    public void name(Swapchain object, String name) {
        nameObject(KHRSwapchain.VK_OBJECT_TYPE_SWAPCHAIN_KHR, object.getHandle(), name);
    }

    public void name(GraphicsPipeline object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_PIPELINE, object.getHandle(), name);
    }

    public void name(ShaderModule object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_SHADER_MODULE, object.getHandle(), name);
    }

    public void name(CommandPool object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_COMMAND_POOL, object.getHandle(), name);
    }

    public void name(CommandBuffer object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_COMMAND_BUFFER, object.getHandle(), name);
    }

    public void name(VulkanSemaphore object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_SEMAPHORE, object.getHandle(), name);
    }

    public void name(VulkanFence object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_FENCE, object.getHandle(), name);
    }

    public void name(DescriptorPool object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_DESCRIPTOR_POOL, object.getHandle(), name);
    }

    public void name(DescriptorSetLayout object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_DESCRIPTOR_SET_LAYOUT, object.getHandle(), name);
    }

    public void name(DescriptorSet object, String name) {
        nameObject(VK11.VK_OBJECT_TYPE_DESCRIPTOR_SET, object.getHandle(), name);
    }

    private void nameObject(int objectType, long objectHandle, String name) {
        Objects.requireNonNull(name, "name");
        if(name.isBlank()) {
            throw new IllegalArgumentException("Vulkan object name must not be blank");
        }
        if(!enabled || objectHandle == VK11.VK_NULL_HANDLE) {
            return;
        }
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkDebugUtilsObjectNameInfoEXT nameInfo = VkDebugUtilsObjectNameInfoEXT.calloc(stack)
                .sType(EXTDebugUtils.VK_STRUCTURE_TYPE_DEBUG_UTILS_OBJECT_NAME_INFO_EXT)
                .objectType(objectType)
                .objectHandle(objectHandle)
                .pObjectName(stack.UTF8(name));
            VulkanResult.check(
                EXTDebugUtils.vkSetDebugUtilsObjectNameEXT(device.getHandle(), nameInfo),
                "name Vulkan object"
            );
        }
    }
}
