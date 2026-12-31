package ca.artemis.vulkan.api.pipeline;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;

/**
 * Vertex binding and attribute state for graphics-pipeline creation.
 * <p>
 * Validation detects duplicate bindings, duplicate attribute locations, negative values, and undefined attribute
 * formats before pipeline creation reaches Vulkan.
 */
public class VertexInputState {

    private final List<VertexInputBindingDescription> bindingDescriptions = new ArrayList<>(); 

    /**
     * Writes this state into LWJGL pipeline-creation memory.
     *
     * @param stack memory stack receiving the native structures
     * @return populated vertex-input state create-info
     */
    public VkPipelineVertexInputStateCreateInfo buildVertexInputStateCreateInfo(MemoryStack stack) {
        List<VertexInputAttributeDescription> attributeDescriptions = new ArrayList<>(); 

        VkVertexInputBindingDescription.Buffer pVertexInputBindingDescription = VkVertexInputBindingDescription.calloc(bindingDescriptions.size(), stack);
        for(int i = 0; i < bindingDescriptions.size(); i++) {
            VertexInputBindingDescription bindingDescription = bindingDescriptions.get(i); 
            pVertexInputBindingDescription.get(i)
                .binding(bindingDescription.binding)
                .stride(bindingDescription.stride)
                .inputRate(bindingDescription.inputRate);

            attributeDescriptions.addAll(bindingDescription.attributeDescriptions);
        }

        VkVertexInputAttributeDescription.Buffer pVertexInputAttributeDescription = VkVertexInputAttributeDescription.calloc(attributeDescriptions.size(), stack);
        for(int i = 0; i < attributeDescriptions.size(); i++) {
            VertexInputAttributeDescription attributeDescription = attributeDescriptions.get(i); 
            pVertexInputAttributeDescription.get(i)
                .binding(attributeDescription.binding)
                .location(attributeDescription.location)
                .format(attributeDescription.format)
                .offset(attributeDescription.offset);
        }

        return VkPipelineVertexInputStateCreateInfo.calloc(stack)
            .sType(VK11.VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
            .pVertexBindingDescriptions(pVertexInputBindingDescription)
            .pVertexAttributeDescriptions(pVertexInputAttributeDescription);
    }

    /**
     * Validates cross-binding and cross-attribute constraints.
     *
     * @throws IllegalStateException if duplicate or undefined state is present
     */
    public void validate() {
        Set<Integer> bindings = new HashSet<>();
        Set<Integer> locations = new HashSet<>();
        for(VertexInputBindingDescription bindingDescription : bindingDescriptions) {
            if(!bindings.add(bindingDescription.binding)) {
                throw new IllegalStateException("Duplicate vertex input binding: " + bindingDescription.binding);
            }
            if(bindingDescription.inputRate != VK11.VK_VERTEX_INPUT_RATE_VERTEX
                && bindingDescription.inputRate != VK11.VK_VERTEX_INPUT_RATE_INSTANCE) {
                throw new IllegalStateException("Vertex input rate must be VK_VERTEX_INPUT_RATE_VERTEX or VK_VERTEX_INPUT_RATE_INSTANCE");
            }
            if(!bindingDescription.attributeDescriptions.isEmpty() && bindingDescription.stride == 0) {
                throw new IllegalStateException("Vertex input binding stride must be positive when attributes are present");
            }
            for(VertexInputAttributeDescription attributeDescription : bindingDescription.attributeDescriptions) {
                if(!locations.add(attributeDescription.location)) {
                    throw new IllegalStateException("Duplicate vertex input attribute location: " + attributeDescription.location);
                }
                if(attributeDescription.format == VK11.VK_FORMAT_UNDEFINED) {
                    throw new IllegalStateException("Vertex input attribute format must not be VK_FORMAT_UNDEFINED");
                }
                if(attributeDescription.offset >= bindingDescription.stride) {
                    throw new IllegalStateException("Vertex input attribute offset must be smaller than the binding stride");
                }
                int formatBytes = VertexFormatSizes.byteSize(attributeDescription.format);
                if(formatBytes > 0 && attributeDescription.offset + formatBytes > bindingDescription.stride) {
                    throw new IllegalStateException("Vertex input attribute exceeds the binding stride");
                }
            }
        }
    }

    /**
     * Adds one vertex binding description.
     *
     * @param vertexInputBindingDescription binding description to add
     * @return this state object
     */
    public VertexInputState addBinding(VertexInputBindingDescription vertexInputBindingDescription) {
        bindingDescriptions.add(Objects.requireNonNull(vertexInputBindingDescription, "vertexInputBindingDescription"));
        return this;
    }

    /**
     * One vertex buffer binding and the attributes sourced from it.
     */
    public static class VertexInputBindingDescription {
        
        private final int binding;
        private final int stride;
        private final int inputRate;
        private final List<VertexInputAttributeDescription> attributeDescriptions = new ArrayList<>(); 

        /**
         * Creates a vertex binding description.
         *
         * @param binding vertex binding index
         * @param stride byte stride between consecutive elements
         * @param inputRate Vulkan vertex input rate
         * @throws IllegalArgumentException if binding or stride is negative
         */
        public VertexInputBindingDescription(int binding, int stride, int inputRate) {
            if(binding < 0) {
                throw new IllegalArgumentException("Vertex input binding must not be negative");
            }
            if(stride < 0) {
                throw new IllegalArgumentException("Vertex input stride must not be negative");
            }
            this.binding = binding;
            this.stride = stride;
            this.inputRate = inputRate;
        }

        /**
         * Adds one attribute sourced from this binding.
         *
         * @param location shader input location
         * @param format Vulkan vertex attribute format
         * @param offset byte offset within one vertex element
         * @return this binding description
         */
        public VertexInputBindingDescription addAttributes(int location, int format, int offset) {
            if(location < 0) {
                throw new IllegalArgumentException("Vertex input attribute location must not be negative");
            }
            if(offset < 0) {
                throw new IllegalArgumentException("Vertex input attribute offset must not be negative");
            }
            attributeDescriptions.add(new VertexInputAttributeDescription(binding, location, format, offset));
            return this;
        }
    }
    
    private static class VertexInputAttributeDescription {

        private final int binding;
        private final int location;
        private final int format;
        private final int offset;

        public VertexInputAttributeDescription(int binding, int location, int format, int offset) {
            this.binding = binding;
            this.location = location;
            this.format = format;
            this.offset = offset;
        }
    }
}