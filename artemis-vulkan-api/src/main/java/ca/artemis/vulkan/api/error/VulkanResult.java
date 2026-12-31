package ca.artemis.vulkan.api.error;

import java.util.Objects;

import org.lwjgl.vulkan.KHRSurface;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK11;

/**
 * Centralized checking and human-readable description of Vulkan/VMA result codes.
 */
public final class VulkanResult {

    private VulkanResult() {
    }

    /**
     * Requires a result to be {@code VK_SUCCESS}.
     *
     * @param result Vulkan/VMA result code
     * @param operation human-readable operation included in failure messages
     * @throws VulkanException if the result is not {@code VK_SUCCESS}
     */
    public static void check(int result, String operation) {
        Objects.requireNonNull(operation, "operation");
        if(result != VK11.VK_SUCCESS) {
            throw new VulkanException(operation, result);
        }
    }

    /**
     * Requires a result to be one of several accepted Vulkan status codes.
     *
     * @param result Vulkan/VMA result code
     * @param operation human-readable operation included in failure messages
     * @param acceptedResults result codes treated as successful for the operation
     * @throws VulkanException if the result is not accepted
     */
    public static void checkOneOf(int result, String operation, int... acceptedResults) {
        Objects.requireNonNull(operation, "operation");
        for(int acceptedResult : acceptedResults) {
            if(result == acceptedResult) {
                return;
            }
        }
        throw new VulkanException(operation, result);
    }

    /**
     * Returns a symbolic name for common Vulkan/VMA result codes.
     *
     * @param result result code to describe
     * @return a symbolic result name, or a numeric fallback for unknown values
     */
    public static String describe(int result) {
        return switch(result) {
            case VK11.VK_SUCCESS -> "VK_SUCCESS";
            case VK11.VK_NOT_READY -> "VK_NOT_READY";
            case VK11.VK_TIMEOUT -> "VK_TIMEOUT";
            case VK11.VK_EVENT_SET -> "VK_EVENT_SET";
            case VK11.VK_EVENT_RESET -> "VK_EVENT_RESET";
            case VK11.VK_INCOMPLETE -> "VK_INCOMPLETE";
            case VK11.VK_ERROR_OUT_OF_HOST_MEMORY -> "VK_ERROR_OUT_OF_HOST_MEMORY";
            case VK11.VK_ERROR_OUT_OF_DEVICE_MEMORY -> "VK_ERROR_OUT_OF_DEVICE_MEMORY";
            case VK11.VK_ERROR_INITIALIZATION_FAILED -> "VK_ERROR_INITIALIZATION_FAILED";
            case VK11.VK_ERROR_DEVICE_LOST -> "VK_ERROR_DEVICE_LOST";
            case VK11.VK_ERROR_MEMORY_MAP_FAILED -> "VK_ERROR_MEMORY_MAP_FAILED";
            case VK11.VK_ERROR_LAYER_NOT_PRESENT -> "VK_ERROR_LAYER_NOT_PRESENT";
            case VK11.VK_ERROR_EXTENSION_NOT_PRESENT -> "VK_ERROR_EXTENSION_NOT_PRESENT";
            case VK11.VK_ERROR_FEATURE_NOT_PRESENT -> "VK_ERROR_FEATURE_NOT_PRESENT";
            case VK11.VK_ERROR_INCOMPATIBLE_DRIVER -> "VK_ERROR_INCOMPATIBLE_DRIVER";
            case VK11.VK_ERROR_TOO_MANY_OBJECTS -> "VK_ERROR_TOO_MANY_OBJECTS";
            case VK11.VK_ERROR_FORMAT_NOT_SUPPORTED -> "VK_ERROR_FORMAT_NOT_SUPPORTED";
            case VK11.VK_ERROR_FRAGMENTED_POOL -> "VK_ERROR_FRAGMENTED_POOL";
            case VK11.VK_ERROR_UNKNOWN -> "VK_ERROR_UNKNOWN";
            case KHRSurface.VK_ERROR_SURFACE_LOST_KHR -> "VK_ERROR_SURFACE_LOST_KHR";
            case KHRSurface.VK_ERROR_NATIVE_WINDOW_IN_USE_KHR -> "VK_ERROR_NATIVE_WINDOW_IN_USE_KHR";
            case KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR -> "VK_ERROR_OUT_OF_DATE_KHR";
            default -> "unrecognized VkResult";
        };
    }
}
