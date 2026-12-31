package ca.artemis.vulkan.api.descriptor;

import java.nio.LongBuffer;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import ca.artemis.vulkan.api.error.VulkanResult;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.vulkan.api.memory.VulkanSampler;

/**
 * Allocated Vulkan descriptor set.
 * <p>
 * Descriptor sets are pool-owned by default, so this type intentionally does not implement {@link AutoCloseable}. When
 * the pool was created with {@code VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT}, {@link #free()} explicitly
 * returns the set to its pool.
 * <p>
 * The set does not currently copy or retain references to resources written into it. Callers must ensure buffers,
 * image views, and samplers referenced by descriptors remain alive for as long as commands using them may execute.
 */
public class DescriptorSet {
    
    private final VulkanDevice device;
    private final DescriptorPool descriptorPool;
    private final long handle;
    private final DescriptorSetLayout layout;
    private boolean freed;

    /**
     * Allocates one descriptor set from a pool.
     *
     * @param device logical device used for allocation
     * @param descriptorPool pool supplying the allocation
     * @param descriptorSetLayout layout of the set to allocate
     * @throws ca.artemis.vulkan.api.error.VulkanException if allocation fails
     */
    public DescriptorSet(VulkanDevice device, DescriptorPool descriptorPool, DescriptorSetLayout descriptorSetLayout) {
        this.device = Objects.requireNonNull(device, "device");
        this.descriptorPool = Objects.requireNonNull(descriptorPool, "descriptorPool");
        this.layout = Objects.requireNonNull(descriptorSetLayout, "descriptorSetLayout");
        this.handle = createHandle(device, descriptorPool, descriptorSetLayout);
    }

    /**
     * Buffer descriptor write data.
     */
    public record BufferDescriptor(VulkanBuffer buffer, long offset, long range) {
        public BufferDescriptor {
            Objects.requireNonNull(buffer, "buffer");
            if(offset < 0 || range <= 0) {
                throw new IllegalArgumentException("Buffer descriptor offset must be non-negative and range positive");
            }
            if(offset >= buffer.getByteSize() || range > buffer.getByteSize() - offset) {
                throw new IllegalArgumentException("Buffer descriptor range exceeds the buffer size");
            }
        }
    }

    /**
     * Image descriptor write data. Presence of the image view and sampler is explicit because sampler-only,
     * image-only, and combined-image-sampler descriptors use different component combinations.
     */
    public record ImageDescriptor(Optional<VulkanImageView> imageView, Optional<VulkanSampler> sampler, int imageLayout) {
        public ImageDescriptor {
            Objects.requireNonNull(imageView, "imageView");
            Objects.requireNonNull(sampler, "sampler");
            if(imageView.isEmpty() && sampler.isEmpty()) {
                throw new IllegalArgumentException("Image descriptor requires an image view, a sampler, or both");
            }
        }

        public static ImageDescriptor combinedImageSampler(VulkanImageView imageView, VulkanSampler sampler, int imageLayout) {
            return new ImageDescriptor(
                Optional.of(Objects.requireNonNull(imageView, "imageView")),
                Optional.of(Objects.requireNonNull(sampler, "sampler")),
                imageLayout
            );
        }

        public static ImageDescriptor image(VulkanImageView imageView, int imageLayout) {
            return new ImageDescriptor(
                Optional.of(Objects.requireNonNull(imageView, "imageView")),
                Optional.empty(),
                imageLayout
            );
        }

        public static ImageDescriptor sampler(VulkanSampler sampler) {
            return new ImageDescriptor(
                Optional.empty(),
                Optional.of(Objects.requireNonNull(sampler, "sampler")),
                VK11.VK_IMAGE_LAYOUT_UNDEFINED
            );
        }
    }

    /**
     * One descriptor write request. Implementations determine whether buffer or image descriptor info is used.
     */
    public sealed interface Write permits BufferWrite, ImageWrite {
    }

    /**
     * Consecutive buffer descriptors written to one binding/array range.
     */
    public record BufferWrite(int binding, int firstArrayElement, DescriptorType descriptorType, List<BufferDescriptor> descriptors) implements Write {
        public BufferWrite {
            Objects.requireNonNull(descriptorType, "descriptorType");
            descriptors = List.copyOf(Objects.requireNonNull(descriptors, "descriptors"));
            validateWriteShape(binding, firstArrayElement, descriptors.size());
        }
    }

    /**
     * Consecutive image descriptors written to one binding/array range.
     */
    public record ImageWrite(int binding, int firstArrayElement, DescriptorType descriptorType, List<ImageDescriptor> descriptors) implements Write {
        public ImageWrite {
            Objects.requireNonNull(descriptorType, "descriptorType");
            descriptors = List.copyOf(Objects.requireNonNull(descriptors, "descriptors"));
            validateWriteShape(binding, firstArrayElement, descriptors.size());
        }
    }

    /**
     * Writes one buffer descriptor at array element zero of a binding.
     *
     * @param buffer buffer referenced by the descriptor
     * @param range byte range visible through the descriptor
     * @param offset byte offset within the buffer
     * @param binding binding index to update
     * @param descriptorType descriptor type
     * @throws IllegalArgumentException if the range/offset are invalid for the buffer or payload type
     */
    public void updateDescriptorBuffer(VulkanBuffer buffer, long range, long offset, int binding, DescriptorType descriptorType){
        updateBufferDescriptors(binding, 0, descriptorType, new BufferDescriptor(buffer, offset, range));
    }

    /**
     * Writes consecutive buffer descriptors starting at a binding/array element.
     *
     * @param binding binding index to update
     * @param firstArrayElement first array element to update
     * @param descriptorType descriptor type
     * @param descriptors descriptor write data
     */
    public void updateBufferDescriptors(int binding, int firstArrayElement, DescriptorType descriptorType, BufferDescriptor... descriptors) {
        updateWrites(List.of(new BufferWrite(binding, firstArrayElement, descriptorType, List.of(descriptors))));
    }

    /**
     * Writes one image descriptor at array element zero of a binding.
     *
     * @param descriptor image descriptor component data
     * @param binding binding index to update
     * @param descriptorType descriptor type
     */
    public void updateDescriptorImage(ImageDescriptor descriptor, int binding, DescriptorType descriptorType){
        updateImageDescriptors(binding, 0, descriptorType, descriptor);
    }

    /**
     * Writes consecutive image descriptors starting at a binding/array element.
     *
     * @param binding binding index to update
     * @param firstArrayElement first array element to update
     * @param descriptorType descriptor type
     * @param descriptors descriptor write data
     */
    public void updateImageDescriptors(int binding, int firstArrayElement, DescriptorType descriptorType, ImageDescriptor... descriptors) {
        updateWrites(List.of(new ImageWrite(binding, firstArrayElement, descriptorType, List.of(descriptors))));
    }

    /**
     * Applies multiple independent descriptor writes in one Vulkan update call.
     *
     * @param writes non-empty list of write requests
     */
    public void updateWrites(List<Write> writes) {
        validateUsable();
        Objects.requireNonNull(writes, "writes");
        if(writes.isEmpty()) {
            throw new IllegalArgumentException("Descriptor update requires at least one write");
        }
        for(Write write : writes) {
            validateWriteAgainstLayout(Objects.requireNonNull(write, "write"));
        }

        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer nativeWrites = VkWriteDescriptorSet.calloc(writes.size(), stack);
            for(int i = 0; i < writes.size(); i++) {
                Write write = writes.get(i);
                VkWriteDescriptorSet nativeWrite = nativeWrites.get(i)
                    .sType(VK11.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                    .dstSet(handle);
                if(write instanceof BufferWrite bufferWrite) {
                    VkDescriptorBufferInfo.Buffer infos = VkDescriptorBufferInfo.calloc(bufferWrite.descriptors().size(), stack);
                    for(int j = 0; j < bufferWrite.descriptors().size(); j++) {
                        BufferDescriptor descriptor = bufferWrite.descriptors().get(j);
                        infos.get(j)
                            .buffer(descriptor.buffer().getHandle())
                            .offset(descriptor.offset())
                            .range(descriptor.range());
                    }
                    nativeWrite
                        .dstBinding(bufferWrite.binding())
                        .dstArrayElement(bufferWrite.firstArrayElement())
                        .descriptorCount(bufferWrite.descriptors().size())
                        .descriptorType(bufferWrite.descriptorType().getVulkanType())
                        .pBufferInfo(infos);
                } else if(write instanceof ImageWrite imageWrite) {
                    VkDescriptorImageInfo.Buffer infos = VkDescriptorImageInfo.calloc(imageWrite.descriptors().size(), stack);
                    for(int j = 0; j < imageWrite.descriptors().size(); j++) {
                        ImageDescriptor descriptor = imageWrite.descriptors().get(j);
                        infos.get(j)
                            .imageView(descriptor.imageView().map(VulkanImageView::getHandle).orElse(VK11.VK_NULL_HANDLE))
                            .sampler(descriptor.sampler().map(VulkanSampler::getHandle).orElse(VK11.VK_NULL_HANDLE))
                            .imageLayout(descriptor.imageLayout());
                    }
                    nativeWrite
                        .dstBinding(imageWrite.binding())
                        .dstArrayElement(imageWrite.firstArrayElement())
                        .descriptorCount(imageWrite.descriptors().size())
                        .descriptorType(imageWrite.descriptorType().getVulkanType())
                        .pImageInfo(infos);
                }
            }
            VK11.vkUpdateDescriptorSets(device.getHandle(), nativeWrites, null);
        }
    }

    private void validateWriteAgainstLayout(Write write) {
        if(write instanceof BufferWrite bufferWrite) {
            validateWriteIndices(bufferWrite.binding(), bufferWrite.firstArrayElement(), bufferWrite.descriptors().size());
            DescriptorWriteValidator.validatePayloadType(bufferWrite.descriptorType(), DescriptorWriteValidator.WritePayload.BUFFER);
            layout.validateWrite(bufferWrite.binding(), bufferWrite.firstArrayElement(), bufferWrite.descriptors().size(), bufferWrite.descriptorType());
        } else if(write instanceof ImageWrite imageWrite) {
            validateWriteIndices(imageWrite.binding(), imageWrite.firstArrayElement(), imageWrite.descriptors().size());
            DescriptorWriteValidator.validatePayloadType(imageWrite.descriptorType(), DescriptorWriteValidator.WritePayload.IMAGE);
            layout.validateWrite(imageWrite.binding(), imageWrite.firstArrayElement(), imageWrite.descriptors().size(), imageWrite.descriptorType());
            validateImageComponents(imageWrite.descriptorType(), imageWrite.descriptors());
        }
    }

    private static void validateImageComponents(DescriptorType descriptorType, List<ImageDescriptor> descriptors) {
        for(ImageDescriptor descriptor : descriptors) {
            DescriptorWriteValidator.validateImageComponents(
                descriptorType,
                descriptor.imageView().isPresent(),
                descriptor.sampler().isPresent(),
                descriptor.imageLayout()
            );
        }
    }

    /**
     * Frees this descriptor set from its pool. The pool must have been created with
     * {@code VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT}.
     *
     */
    public void free() {
        if(freed) {
            return;
        }
        if(descriptorPool.isClosed()) {
            freed = true;
            return;
        }
        if(!descriptorPool.allowsIndividualFreeing()) {
            throw new IllegalStateException("Descriptor pool was not created with VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT");
        }
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VulkanResult.check(
                VK11.vkFreeDescriptorSets(device.getHandle(), descriptorPool.getHandle(), stack.longs(handle)),
                "free descriptor set"
            );
            freed = true;
        }
    }

    private void validateNotFreed() {
        if(freed) {
            throw new IllegalStateException("Descriptor set has already been freed");
        }
    }

    private void validateUsable() {
        validateNotFreed();
        if(descriptorPool.isClosed()) {
            throw new IllegalStateException("Descriptor pool owning this descriptor set has been closed");
        }
    }

    private static void validateWriteShape(int binding, int firstArrayElement, int count) {
        validateWriteIndices(binding, firstArrayElement, count);
    }

    private static void validateWriteIndices(int binding, int firstArrayElement, int count) {
        if(binding < 0 || firstArrayElement < 0) {
            throw new IllegalArgumentException("Descriptor binding and first array element must not be negative");
        }
        if(count <= 0) {
            throw new IllegalArgumentException("Descriptor write count must be positive");
        }
    }

    private long createHandle(VulkanDevice device, DescriptorPool descriptorPool, DescriptorSetLayout descriptorSetLayout) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorSetAllocateInfo pAllocateInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                .descriptorPool(descriptorPool.getHandle())
                .pSetLayouts(stack.callocLong(1).put(0, descriptorSetLayout.getHandle()));
            
            LongBuffer pDescriptorSet = stack.callocLong(1);
            int error = VK11.vkAllocateDescriptorSets(device.getHandle(), pAllocateInfo, pDescriptorSet);
            VulkanResult.check(error, "create descriptor set");

            return pDescriptorSet.get(0);
        }
    }

    public long getHandle() {
        validateUsable();
        return handle;
    }
}
