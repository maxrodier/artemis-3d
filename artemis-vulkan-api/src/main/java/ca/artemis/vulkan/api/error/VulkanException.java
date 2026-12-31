package ca.artemis.vulkan.api.error;

/**
 * Runtime exception raised when a Vulkan or VMA operation returns an unexpected error code.
 */
public class VulkanException extends RuntimeException {

    private final int result;

    public VulkanException(String operation, int result) {
        super(operation + " failed with " + VulkanResult.describe(result) + " (" + result + ")");
        this.result = result;
    }

    public int getResult() {
        return result;
    }
}
