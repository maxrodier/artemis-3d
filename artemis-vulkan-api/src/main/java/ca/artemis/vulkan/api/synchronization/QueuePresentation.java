package ca.artemis.vulkan.api.synchronization;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkPresentInfoKHR;

import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.framebuffer.Swapchain;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Immutable description of one or more swapchain presentations.
 */
public final class QueuePresentation {

    private final long[] waitSemaphores;
    private final long[] swapchains;
    private final int[] imageIndices;

    private QueuePresentation(Builder builder) {
        this.waitSemaphores = builder.waitSemaphores.stream().mapToLong(Long::longValue).toArray();
        this.swapchains = builder.swapchains.stream().mapToLong(Long::longValue).toArray();
        this.imageIndices = builder.imageIndices.stream().mapToInt(Integer::intValue).toArray();
    }

    /**
     * Presents the described swapchain images and returns the typed presentation outcome so the caller can handle
     * out-of-date/suboptimal presentation according to its recreation policy.
     *
     * @param queue presentation queue; queue access must be externally synchronized
     * @return typed presentation outcome
     * @throws ca.artemis.vulkan.api.error.VulkanException for Vulkan errors other than out-of-date presentation
     */
    public PresentationResult present(VkQueue queue) {
        Objects.requireNonNull(queue, "queue");
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkPresentInfoKHR presentInfo = VkPresentInfoKHR.calloc(stack)
                .sType(KHRSwapchain.VK_STRUCTURE_TYPE_PRESENT_INFO_KHR)
                .swapchainCount(swapchains.length)
                .pSwapchains(stack.longs(swapchains))
                .pImageIndices(stack.ints(imageIndices));
            if(waitSemaphores.length != 0) {
                presentInfo.pWaitSemaphores(stack.longs(waitSemaphores));
            }
            int result = KHRSwapchain.vkQueuePresentKHR(queue, presentInfo);
            VulkanResult.checkOneOf(
                result,
                "present swapchain image",
                VK11.VK_SUCCESS,
                KHRSwapchain.VK_SUBOPTIMAL_KHR,
                KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR
            );
            return switch(result) {
                case VK11.VK_SUCCESS -> PresentationResult.PRESENTED;
                case KHRSwapchain.VK_SUBOPTIMAL_KHR -> PresentationResult.SUBOPTIMAL;
                case KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR -> PresentationResult.OUT_OF_DATE;
                default -> throw new IllegalStateException("Accepted presentation result is not mapped: " + result);
            };
        }
    }

    /**
     * Typed high-level presentation status. Suboptimal and out-of-date remain explicit so callers can implement
     * their own swapchain recreation policy.
     */
    public enum PresentationResult {
        PRESENTED,
        SUBOPTIMAL,
        OUT_OF_DATE
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builder for immutable queue presentations.
     */
    public static final class Builder extends SingleUseBuilder {

        private final List<Long> waitSemaphores = new ArrayList<>();
        private final List<Long> swapchains = new ArrayList<>();
        private final List<Integer> imageIndices = new ArrayList<>();

        public Builder addWaitSemaphore(VulkanSemaphore semaphore) {
            validateNotConsumed();
            waitSemaphores.add(Objects.requireNonNull(semaphore, "semaphore").getHandle());
            return this;
        }

        public Builder addSwapchain(Swapchain swapchain, int imageIndex) {
            validateNotConsumed();
            Objects.requireNonNull(swapchain, "swapchain");
            if(imageIndex < 0 || imageIndex >= swapchain.getImageCount()) {
                throw new IllegalArgumentException("Swapchain image index is outside the swapchain image range");
            }
            swapchains.add(swapchain.getHandle());
            imageIndices.add(imageIndex);
            return this;
        }

        public QueuePresentation build() {
            consume();
            if(swapchains.isEmpty()) {
                throw new IllegalStateException("Queue presentation requires at least one swapchain image");
            }
            return new QueuePresentation(this);
        }
    }
}
