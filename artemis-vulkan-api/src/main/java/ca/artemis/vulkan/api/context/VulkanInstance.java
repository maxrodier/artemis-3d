package ca.artemis.vulkan.api.context;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.glfw.GLFWVulkan;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.EXTDebugUtils;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackDataEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCallbackEXT;
import org.lwjgl.vulkan.VkDebugUtilsMessengerCreateInfoEXT;
import org.lwjgl.vulkan.VkApplicationInfo;
import org.lwjgl.vulkan.VkInstance;
import org.lwjgl.vulkan.VkInstanceCreateInfo;
import org.lwjgl.vulkan.VkLayerProperties;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.error.VulkanResult;

/**
 * Vulkan instance wrapper.
 * <p>
 * The instance requests the engine's Vulkan 1.2 baseline and the extensions required by GLFW. Validation-layer
 * enablement is explicit; requesting an unavailable validation layer fails before instance creation.
 */
public class VulkanInstance extends NativeResource {

    private static final String DEFAULT_APPLICATION_NAME = "Artemis";
    private static final String DEFAULT_ENGINE_NAME = "Artemis Engine";

    private final VkInstance handle;
    private final VkDebugUtilsMessengerCallbackEXT debugCallback;
    private final long debugMessenger;
    private final boolean debugUtilsEnabled;

    /**
     * Creates an instance using the default application name, engine name, and disabled validation.
     */
    public VulkanInstance() {
        this(DEFAULT_APPLICATION_NAME, DEFAULT_ENGINE_NAME, false);
    }

    /**
     * Creates an instance using explicit application metadata.
     *
     * @param applicationName application name reported to Vulkan
     * @param engineName engine name reported to Vulkan
     * @param validationEnabled whether to request the Khronos validation layer
     * @throws ca.artemis.vulkan.api.error.VulkanException if instance creation fails
     */
    public VulkanInstance(String applicationName, String engineName, boolean validationEnabled) {
        this.debugCallback = validationEnabled ? createDebugCallback() : null;
        this.debugUtilsEnabled = isDebugUtilsExtensionAvailable();
        if(validationEnabled && !debugUtilsEnabled) {
            debugCallback.free();
            throw new IllegalStateException(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME
                + " is required for validation diagnostics but is not available");
        }
        VkInstance createdInstance = null;
        long createdMessenger = 0;
        try {
            createdInstance = createHandle(applicationName, engineName, validationEnabled, debugUtilsEnabled, debugCallback);
            createdMessenger = validationEnabled ? createDebugMessenger(createdInstance, debugCallback) : 0;
        } catch(RuntimeException | Error e) {
            if(createdInstance != null) {
                VK11.vkDestroyInstance(createdInstance, null);
            }
            if(debugCallback != null) {
                debugCallback.free();
            }
            throw e;
        }
        this.handle = createdInstance;
        this.debugMessenger = createdMessenger;
    }

    /**
     * Destroys the Vulkan instance. All objects derived from the instance must already be closed.
     */
    @Override
    protected void closeResource() {
        if(debugMessenger != 0) {
            EXTDebugUtils.vkDestroyDebugUtilsMessengerEXT(handle, debugMessenger, null);
        }
        VK11.vkDestroyInstance(handle, null);
        if(debugCallback != null) {
            debugCallback.free();
        }
    }

    public VkInstance getHandle() {
        requireOpen();
        return handle;
    }

    /**
     * Returns whether the debug-utils instance extension was available and enabled.
     *
     * @return true when debug labels and object naming may be used
     */
    public boolean isDebugUtilsEnabled() {
        requireOpen();
        return debugUtilsEnabled;
    }

    private VkInstance createHandle(String applicationName, String engineName, boolean validationEnabled,
        boolean enableDebugUtils, VkDebugUtilsMessengerCallbackEXT callback) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer ppRequiredExtentions = GLFWVulkan.glfwGetRequiredInstanceExtensions();
            if(ppRequiredExtentions == null) {
                throw new IllegalStateException("GLFW did not report any required Vulkan instance extensions");
            }

            PointerBuffer ppEnabledLayerNames = null;
            boolean debugUtilsAlreadyPresent = false;
            for(int i = 0; i < ppRequiredExtentions.remaining(); i++) {
                if(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME.equals(MemoryUtil.memUTF8(ppRequiredExtentions.get(i)))) {
                    debugUtilsAlreadyPresent = true;
                    break;
                }
            }
            int debugUtilsExtensionCount = enableDebugUtils && !debugUtilsAlreadyPresent ? 1 : 0;
            PointerBuffer ppEnabledExtensionNames = stack.callocPointer(ppRequiredExtentions.remaining() + debugUtilsExtensionCount);
            for(int i = 0; i < ppRequiredExtentions.remaining(); i++) {
                ppEnabledExtensionNames.put(ppRequiredExtentions.get(i));
            }
            if(debugUtilsExtensionCount != 0) {
                ppEnabledExtensionNames.put(stack.UTF8(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME));
            }
            ppEnabledExtensionNames.flip();
            VkDebugUtilsMessengerCreateInfoEXT pDebugCreateInfo = null;
            if(validationEnabled) {
                requireValidationLayer(stack);
                ByteBuffer[] pEnabledLayerNames = {
                    stack.UTF8("VK_LAYER_KHRONOS_validation")
                };
                ppEnabledLayerNames = stack.callocPointer(pEnabledLayerNames.length);
                for(ByteBuffer pEnabledLayerName : pEnabledLayerNames) {
                    ppEnabledLayerNames.put(pEnabledLayerName);
                }
                ppEnabledLayerNames.flip();
                pDebugCreateInfo = createDebugMessengerCreateInfo(stack, callback);
            }

            VkApplicationInfo pApplicationInfo = VkApplicationInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_APPLICATION_INFO)
                .pApplicationName(stack.UTF8(applicationName))
                .applicationVersion(VK11.VK_MAKE_VERSION(1, 0, 0))
                .pEngineName(stack.UTF8(engineName))
                .engineVersion(VK11.VK_MAKE_VERSION(1, 0, 0))
                .apiVersion(VK12.VK_API_VERSION_1_2);

            VkInstanceCreateInfo pCreateInfo = VkInstanceCreateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO)
                .pApplicationInfo(pApplicationInfo)
                .ppEnabledLayerNames(ppEnabledLayerNames)
                .ppEnabledExtensionNames(ppEnabledExtensionNames);
            if(pDebugCreateInfo != null) {
                pCreateInfo.pNext(pDebugCreateInfo.address());
            }

            PointerBuffer pInstance = stack.callocPointer(1);
            int result = VK11.vkCreateInstance(pCreateInfo, null, pInstance);
            VulkanResult.check(result, "create Vulkan instance");
            return new VkInstance(pInstance.get(0), pCreateInfo);
        }
    }

    private VkDebugUtilsMessengerCallbackEXT createDebugCallback() {
        return VkDebugUtilsMessengerCallbackEXT.create((messageSeverity, messageType, pCallbackData, pUserData) -> {
            VkDebugUtilsMessengerCallbackDataEXT callbackData = VkDebugUtilsMessengerCallbackDataEXT.create(pCallbackData);
            String messageId = callbackData.pMessageIdNameString();
            String message = callbackData.pMessageString();
            System.err.printf(
                "[vulkan %s/%s] %s: %s%n",
                severityName(messageSeverity),
                typeName(messageType),
                messageId == null ? "<no-message-id>" : messageId,
                message == null ? "<no-message>" : message.replace('\n', ' ')
            );
            return VK11.VK_FALSE;
        });
    }

    private long createDebugMessenger(VkInstance instance, VkDebugUtilsMessengerCallbackEXT callback) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer pMessenger = stack.callocLong(1);
            VulkanResult.check(
                EXTDebugUtils.vkCreateDebugUtilsMessengerEXT(instance, createDebugMessengerCreateInfo(stack, callback), null, pMessenger),
                "create Vulkan debug messenger"
            );
            return pMessenger.get(0);
        }
    }

    private VkDebugUtilsMessengerCreateInfoEXT createDebugMessengerCreateInfo(MemoryStack stack,
        VkDebugUtilsMessengerCallbackEXT callback) {
        return VkDebugUtilsMessengerCreateInfoEXT.calloc(stack)
            .sType(EXTDebugUtils.VK_STRUCTURE_TYPE_DEBUG_UTILS_MESSENGER_CREATE_INFO_EXT)
            .messageSeverity(
                EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT |
                EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT
            )
            .messageType(
                EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_GENERAL_BIT_EXT |
                EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT |
                EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT
            )
            .pfnUserCallback(callback);
    }

    private String severityName(int severity) {
        if((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_ERROR_BIT_EXT) != 0) return "error";
        if((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_WARNING_BIT_EXT) != 0) return "warning";
        if((severity & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_SEVERITY_INFO_BIT_EXT) != 0) return "info";
        return "verbose";
    }

    private String typeName(int type) {
        if((type & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_PERFORMANCE_BIT_EXT) != 0) return "performance";
        if((type & EXTDebugUtils.VK_DEBUG_UTILS_MESSAGE_TYPE_VALIDATION_BIT_EXT) != 0) return "validation";
        return "general";
    }

    private boolean isDebugUtilsExtensionAvailable() {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer pExtensionCount = stack.callocInt(1);
            VulkanResult.check(VK11.vkEnumerateInstanceExtensionProperties((ByteBuffer) null, pExtensionCount, null),
                "enumerate Vulkan instance extensions");
            org.lwjgl.vulkan.VkExtensionProperties.Buffer extensions = org.lwjgl.vulkan.VkExtensionProperties.calloc(pExtensionCount.get(0), stack);
            VulkanResult.check(VK11.vkEnumerateInstanceExtensionProperties((ByteBuffer) null, pExtensionCount, extensions),
                "enumerate Vulkan instance extensions");
            for(int i = 0; i < pExtensionCount.get(0); i++) {
                if(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME.equals(extensions.get(i).extensionNameString())) {
                    return true;
                }
            }
            return false;
        }
    }

    private void requireValidationLayer(MemoryStack stack) {
        String layerName = "VK_LAYER_KHRONOS_validation";
        IntBuffer pLayerCount = stack.callocInt(1);
        VulkanResult.check(VK11.vkEnumerateInstanceLayerProperties(pLayerCount, null), "enumerate Vulkan instance layers");
        VkLayerProperties.Buffer layers = VkLayerProperties.calloc(pLayerCount.get(0), stack);
        VulkanResult.check(VK11.vkEnumerateInstanceLayerProperties(pLayerCount, layers), "enumerate Vulkan instance layers");
        for(int i = 0; i < pLayerCount.get(0); i++) {
            if(layerName.equals(layers.get(i).layerNameString())) {
                return;
            }
        }
        throw new IllegalStateException(layerName + " was requested but is not available. Install the Vulkan SDK validation layer or configure VK_LAYER_PATH.");
    }
}
