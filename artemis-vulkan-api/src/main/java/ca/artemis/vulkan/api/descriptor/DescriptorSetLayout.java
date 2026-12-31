package ca.artemis.vulkan.api.descriptor;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.Set;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Vulkan descriptor-set layout wrapper.
 * <p>
 * The layout describes binding numbers, descriptor types, counts, and shader-stage visibility. It must outlive
 * pipelines and descriptor sets that depend on it.
 */
public class DescriptorSetLayout extends NativeResource {

    private final VulkanDevice device;
    private final long handle;
    private final Map<Integer, BindingInfo> bindings;

    private DescriptorSetLayout(VulkanDevice device, long handle, Map<Integer, BindingInfo> bindings) {
        this.device = Objects.requireNonNull(device, "device");
        this.handle = handle;
        this.bindings = Map.copyOf(bindings);
    }

    /**
     * Destroys the descriptor-set layout. Dependent pipelines and descriptor sets must no longer use it.
     */
    @Override
    protected void closeResource() {
        VK11.vkDestroyDescriptorSetLayout(device.getHandle(), handle, null);
    }

    public long getHandle() {
        requireOpen();
        return handle;
    }

    /**
     * Validates a descriptor write against this layout.
     *
     * @param binding binding index
     * @param firstArrayElement first array element
     * @param writeCount number of consecutive descriptors written
     * @param descriptorType descriptor type being written
     */
    public void validateWrite(int binding, int firstArrayElement, int writeCount, DescriptorType descriptorType) {
        requireOpen();
        Objects.requireNonNull(descriptorType, "descriptorType");
        BindingInfo info = bindings.get(binding);
        if(info == null) {
            throw new IllegalArgumentException("Descriptor binding does not exist in the set layout: " + binding);
        }
        if(info.descriptorType() != descriptorType) {
            throw new IllegalArgumentException("Descriptor type " + descriptorType + " does not match the set layout binding " + binding
                + " type " + info.descriptorType());
        }
        if(firstArrayElement < 0 || writeCount <= 0 || firstArrayElement + writeCount > info.descriptorCount()) {
            throw new IllegalArgumentException("Descriptor write range exceeds the array size of binding " + binding);
        }
    }

    /**
     * Returns whether this layout contains a binding.
     *
     * @param binding binding index
     * @return true when present
     */
    public boolean hasBinding(int binding) {
        requireOpen();
        return bindings.containsKey(binding);
    }

    private record BindingInfo(DescriptorType descriptorType, int descriptorCount, int stageFlags) {
    }

    /**
     * Builder for descriptor-set layouts with duplicate-binding validation.
     */
    public static class Builder extends SingleUseBuilder {

        private final List<DescriptorSetLayoutBinding> descriptorSetLayoutBindings = new ArrayList<>();

        /**
         * Creates the descriptor-set layout after validating all bindings.
         *
         * @param device logical device used for creation
         * @return the constructed descriptor-set layout
         * @throws IllegalStateException if no bindings exist or binding definitions are invalid
         * @throws ca.artemis.vulkan.api.error.VulkanException if native creation fails
         */
        public DescriptorSetLayout build(VulkanDevice device) {
            consume();
            validate();
            Objects.requireNonNull(device, "device");

            try(MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorSetLayoutBinding.Buffer pLayoutBindings = VkDescriptorSetLayoutBinding.calloc(descriptorSetLayoutBindings.size(), stack);
                for(int i = 0; i < descriptorSetLayoutBindings.size(); i++) {
                    DescriptorSetLayoutBinding descriptorSetLayoutBinding = descriptorSetLayoutBindings.get(i);
                    pLayoutBindings.get(i)
                        .binding(descriptorSetLayoutBinding.binding)
                        .descriptorType(descriptorSetLayoutBinding.descriptorType.getVulkanType())
                        .descriptorCount(descriptorSetLayoutBinding.descriptorCount)
                        .stageFlags(descriptorSetLayoutBinding.stageFlags);
                }

                VkDescriptorSetLayoutCreateInfo pLayoutCreateInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(pLayoutBindings);

                LongBuffer pDescriptorSetLayout = stack.callocLong(1);
                int result = VK11.vkCreateDescriptorSetLayout(device.getHandle(), pLayoutCreateInfo, null, pDescriptorSetLayout);
                VulkanResult.check(result, "create descriptor set layout");

                Map<Integer, BindingInfo> bindingInfos = new HashMap<>();
                for(DescriptorSetLayoutBinding binding : descriptorSetLayoutBindings) {
                    bindingInfos.put(binding.binding, new BindingInfo(binding.descriptorType, binding.descriptorCount, binding.stageFlags));
                }
                return new DescriptorSetLayout(device, pDescriptorSetLayout.get(0), bindingInfos);
            }
        }

        private void validate() {
            if(descriptorSetLayoutBindings.isEmpty()) {
                throw new IllegalStateException("Descriptor set layout requires at least one binding");
            }

            Set<Integer> bindings = new HashSet<>();
            for(DescriptorSetLayoutBinding binding : descriptorSetLayoutBindings) {
                if(!bindings.add(binding.binding)) {
                    throw new IllegalStateException("Duplicate descriptor set layout binding: " + binding.binding);
                }
            }
        }

        public Builder addDescriptorSetLayoutBinding(int binding, DescriptorType descriptorType, int descriptorCount, int stageFlags) {
            validateNotConsumed();
            Objects.requireNonNull(descriptorType, "descriptorType");
            if(binding < 0) {
                throw new IllegalArgumentException("Descriptor binding must not be negative");
            }
            if(descriptorCount <= 0) {
                throw new IllegalArgumentException("Descriptor count must be positive");
            }
            if(stageFlags == 0) {
                throw new IllegalArgumentException("Descriptor stage flags must not be zero");
            }
            this.descriptorSetLayoutBindings.add(new DescriptorSetLayoutBinding(binding, descriptorType, descriptorCount, stageFlags));
            return this;
        }

        private static class DescriptorSetLayoutBinding {

            private final int binding;
            private final DescriptorType descriptorType;
            private final int descriptorCount;
            private final int stageFlags;

            private DescriptorSetLayoutBinding(int binding, DescriptorType descriptorType, int descriptorCount, int stageFlags) {
                this.binding = binding;
                this.descriptorType = descriptorType;
                this.descriptorCount = descriptorCount;
                this.stageFlags = stageFlags;
            }
        }
    }
}
