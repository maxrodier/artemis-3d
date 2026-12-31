package ca.artemis.engine.vulkan.api.debug;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDebugUtilsLabelEXT;
import org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT;
import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.vulkan.api.context.VulkanDevice;

/**
 * Debug labels and object names for RenderDoc / validation diagnostics.
 * No-ops when disabled. Requires the VK_EXT_debug_utils instance extension
 * (enabled in VulkanInstance).
 */
public final class VkDebug {

    private static boolean enabled = true;

    private VkDebug() {}

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void beginLabel(VkCommandBuffer commandBuffer, MemoryStack stack, String name, float r, float g, float b) {
        if(!enabled) {
            return;
        }
        VkDebugUtilsLabelEXT label = VkDebugUtilsLabelEXT.calloc(stack)
            .sType(EXTDebugUtils.VK_STRUCTURE_TYPE_DEBUG_UTILS_LABEL_EXT)
            .pLabelName(stack.UTF8(name));
        label.color(0, r);
        label.color(1, g);
        label.color(2, b);
        label.color(3, 1.0f);
        EXTDebugUtils.vkCmdBeginDebugUtilsLabelEXT(commandBuffer, label);
    }

    public static void endLabel(VkCommandBuffer commandBuffer) {
        if(!enabled) {
            return;
        }
        EXTDebugUtils.vkCmdEndDebugUtilsLabelEXT(commandBuffer);
    }

    public static void insertLabel(VkCommandBuffer commandBuffer, MemoryStack stack, String name) {
        if(!enabled) {
            return;
        }
        VkDebugUtilsLabelEXT label = VkDebugUtilsLabelEXT.calloc(stack)
            .sType(EXTDebugUtils.VK_STRUCTURE_TYPE_DEBUG_UTILS_LABEL_EXT)
            .pLabelName(stack.UTF8(name));
        EXTDebugUtils.vkCmdInsertDebugUtilsLabelEXT(commandBuffer, label);
    }

    /** objectType e.g. VK_OBJECT_TYPE_IMAGE, VK_OBJECT_TYPE_BUFFER from VK11/EXTDebugUtils. */
    public static void nameObject(VulkanDevice device, MemoryStack stack, long handle, int objectType, String name) {
        if(!enabled) {
            return;
        }
        VkDebugUtilsObjectNameInfoEXT info = VkDebugUtilsObjectNameInfoEXT.calloc(stack)
            .sType(EXTDebugUtils.VK_STRUCTURE_TYPE_DEBUG_UTILS_OBJECT_NAME_INFO_EXT)
            .objectType(objectType)
            .objectHandle(handle)
            .pObjectName(stack.UTF8(name));
        EXTDebugUtils.vkSetDebugUtilsObjectNameEXT(device.getHandle(), info);
    }
}
