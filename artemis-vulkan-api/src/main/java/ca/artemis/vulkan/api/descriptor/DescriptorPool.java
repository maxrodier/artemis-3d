package ca.artemis.vulkan.api.descriptor;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Vulkan descriptor pool.
 * <p>
 * Descriptor sets allocated from this pool are owned by the pool and become invalid when the pool is destroyed.
 * Individual sets may be freed explicitly only when the pool is created with
 * {@code VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT}.
 */
public class DescriptorPool extends NativeResource {

    private final VulkanDevice device;
    private final long handle;
    private final int flags;

    private DescriptorPool(VulkanDevice device, long handle, int flags) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = handle;
        this.flags = flags;
    }

    /**
     * Destroys the pool and all descriptor sets allocated from it.
     * <p>
     * The pool must not be referenced by pending GPU work. Sets allocated from it become invalid when the pool closes.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyDescriptorPool(device.getHandle(), handle, null);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    /**
     * Returns whether descriptor sets allocated from this pool may be freed individually.
     *
     * @return true when the pool was created with {@code VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT}
     */
    public boolean allowsIndividualFreeing() {
        requireOpen();
        return (flags & VK11.VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT) != 0;
    }

    /**
     * Returns the raw pool creation flags for diagnostic and validation decisions.
     *
     * @return Vulkan descriptor-pool creation flags
     */
    public int getFlags() {
        requireOpen();
        return flags;
    }

    /**
     * Builder for a descriptor pool with explicit type capacities and maximum set count.
     */
    public static class Builder extends SingleUseBuilder {

        private int maxSets;
        private int flags;
        private final List<PoolSize> poolSizes = new ArrayList<>();

        /**
         * Creates the descriptor pool after validating capacities.
         *
         * @param device logical device used for creation
         * @return the constructed descriptor pool
         * @throws IllegalStateException if no pool sizes or maximum set count are configured
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public DescriptorPool build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");

            try(MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorPoolSize.Buffer pPoolSizes = VkDescriptorPoolSize.calloc(poolSizes.size(), stack);
                for(int i = 0; i < poolSizes.size(); i++) {
                    PoolSize poolSize = poolSizes.get(i);
                    pPoolSizes.get(i)
                        .type(poolSize.type.getVulkanType())
                        .descriptorCount(poolSize.descriptorCount);
                }

                VkDescriptorPoolCreateInfo pCreateInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .pPoolSizes(pPoolSizes)
                    .maxSets(maxSets)
                    .flags(flags);

                LongBuffer pDescriptorPool = stack.callocLong(1);
                int result = VK11.vkCreateDescriptorPool(device.getHandle(), pCreateInfo, null, pDescriptorPool);
                VulkanResult.check(result, "create descriptor pool");

                return new DescriptorPool(device, pDescriptorPool.get(0), flags);
            }
        }

        private void validate() {
            if(maxSets <= 0) {
                throw new IllegalStateException("Descriptor pool maxSets must be positive");
            }
            if(poolSizes.isEmpty()) {
                throw new IllegalStateException("Descriptor pool requires at least one pool size");
            }
        }

        public Builder addPoolSize(DescriptorType type, int descriptorCount) {
            validateNotConsumed();
            Objects.requireNonNull(type, "type");
            if(descriptorCount <= 0) {
                throw new IllegalArgumentException("Descriptor count must be positive");
            }
            this.poolSizes.add(new PoolSize(type, descriptorCount));
            return this;
        }

        /**
         * Sets Vulkan descriptor-pool creation flags, such as {@code VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT}.
         *
         * @param flags Vulkan descriptor-pool flags
         * @return this builder
         */
        public Builder setFlags(int flags) {
            validateNotConsumed();
            this.flags = flags;
            return this;
        }

        public Builder setMaxSets(int maxSets) {
            validateNotConsumed();
            if(maxSets <= 0) {
                throw new IllegalArgumentException("Max sets must be positive");
            }
            this.maxSets = maxSets;
            return this;
        }

        private static class PoolSize {
            private final DescriptorType type;
            private final int descriptorCount;

            private PoolSize(DescriptorType type, int descriptorCount) {
                this.type = type;
                this.descriptorCount = descriptorCount;
            }
        }
    }
}
