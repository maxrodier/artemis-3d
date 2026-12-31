package ca.artemis.vulkan.api.synchronization;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo;

import ca.artemis.vulkan.api.commands.CommandBuffer;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Immutable description of one queue submission.
 * <p>
 * This is a thin Vulkan submission primitive: it makes wait/signal semaphores, pipeline stages, command buffers, and
 * fence completion explicit without hiding queue-ordering requirements. Submission validates host-visible command-buffer
 * recording state, but queue access and pending-execution lifetime remain the caller's synchronization responsibility.
 */
public final class QueueSubmission {

    private final CommandBuffer[] commandBuffers;
    private final long[] waitSemaphores;
    private final int[] waitStageMasks;
    private final long[] signalSemaphores;

    private QueueSubmission(Builder builder) {
        this.commandBuffers = builder.commandBuffers.toArray(CommandBuffer[]::new);
        this.waitSemaphores = builder.waitSemaphores.stream().mapToLong(Long::longValue).toArray();
        this.waitStageMasks = builder.waitStageMasks.stream().mapToInt(Integer::intValue).toArray();
        this.signalSemaphores = builder.signalSemaphores.stream().mapToLong(Long::longValue).toArray();
    }

    /**
     * Submits the described work to a queue.
     *
     * @param queue destination queue; queue access must be externally synchronized
     * @param fence completion fence, or {@code null} for no fence
     * @param operation operation name used in error diagnostics
     */
    public void submit(VkQueue queue, VulkanFence fence, String operation) {
        Objects.requireNonNull(queue, "queue");
        for(CommandBuffer commandBuffer : commandBuffers) {
            commandBuffer.validateReadyForSubmission();
        }
        long[] commandBufferHandles = new long[commandBuffers.length];
        for(int i = 0; i < commandBuffers.length; i++) {
            commandBufferHandles[i] = commandBuffers[i].getHandle();
        }
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .pCommandBuffers(stack.pointers(commandBufferHandles));
            if(waitSemaphores.length != 0) {
                submitInfo
                    .waitSemaphoreCount(waitSemaphores.length)
                    .pWaitSemaphores(stack.longs(waitSemaphores))
                    .pWaitDstStageMask(stack.ints(waitStageMasks));
            }
            if(signalSemaphores.length != 0) {
                submitInfo.pSignalSemaphores(stack.longs(signalSemaphores));
            }
            VulkanResult.check(
                VK11.vkQueueSubmit(queue, submitInfo, fence == null ? VK11.VK_NULL_HANDLE : fence.getHandle()),
                operation
            );
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /**
     * Builder for immutable queue submissions.
     */
    public static final class Builder extends SingleUseBuilder {

        private final List<CommandBuffer> commandBuffers = new ArrayList<>();
        private final List<Long> waitSemaphores = new ArrayList<>();
        private final List<Integer> waitStageMasks = new ArrayList<>();
        private final List<Long> signalSemaphores = new ArrayList<>();

        public Builder addCommandBuffer(CommandBuffer commandBuffer) {
            validateNotConsumed();
            commandBuffers.add(Objects.requireNonNull(commandBuffer, "commandBuffer"));
            return this;
        }

        public Builder addWaitSemaphore(VulkanSemaphore semaphore, int stageMask) {
            validateNotConsumed();
            if(stageMask == 0) {
                throw new IllegalArgumentException("Wait stage mask must not be zero");
            }
            waitSemaphores.add(Objects.requireNonNull(semaphore, "semaphore").getHandle());
            waitStageMasks.add(stageMask);
            return this;
        }

        public Builder addSignalSemaphore(VulkanSemaphore semaphore) {
            validateNotConsumed();
            signalSemaphores.add(Objects.requireNonNull(semaphore, "semaphore").getHandle());
            return this;
        }

        public QueueSubmission build() {
            consume();
            if(commandBuffers.isEmpty()) {
                throw new IllegalStateException("Queue submission requires at least one command buffer");
            }
            return new QueueSubmission(this);
        }
    }
}
