package ca.artemis.engine.render.vulkan;

import java.util.ArrayList;
import java.util.List;

import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorPool;
import ca.artemis.vulkan.api.descriptor.DescriptorSetLayout;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.vulkan.api.pipeline.ShaderModule;
import ca.artemis.vulkan.api.pipeline.ShaderUtils.ShaderStageKind;

public abstract class ShaderProgram implements AutoCloseable {

    protected final VulkanContext context;
    protected final VulkanDevice device;
    protected DescriptorPool descriptorPool;
    protected DescriptorSetLayout[] descriptorSetLayouts;
    protected GraphicsPipeline graphicsPipeline;
    private final List<ShaderModule> shaderModules = new ArrayList<>();

    protected ShaderProgram(VulkanContext context, RenderPass renderPass) {
        this.context = context;
        this.device = context.getDevice();
        this.descriptorPool = createDescriptorPool(device);
        this.descriptorSetLayouts = createDescriptorSetLayouts(device);
        this.graphicsPipeline = createGraphicsPipeline(device, renderPass);
    }

    @Override
    public void close() throws Exception {
        graphicsPipeline.close();
        closeShaderModules();
        for(DescriptorSetLayout descriptorSetLayout : descriptorSetLayouts) {
            descriptorSetLayout.close();
        }
        descriptorPool.close();
    }

    /** Creates a shader module whose lifetime is owned by this shader program. */
    protected ShaderModule createShaderModule(VulkanDevice device, String path, ShaderStageKind stageKind) {
        ShaderModule shaderModule = new ShaderModule(device, path, stageKind);
        shaderModules.add(shaderModule);
        return shaderModule;
    }

    private void closeShaderModules() {
        for(int i = shaderModules.size() - 1; i >= 0; i--) {
            shaderModules.get(i).close();
        }
        shaderModules.clear();
    }

    protected abstract DescriptorPool createDescriptorPool(VulkanDevice device);
    protected abstract DescriptorSetLayout[] createDescriptorSetLayouts(VulkanDevice device);
    protected abstract GraphicsPipeline createGraphicsPipeline(VulkanDevice device, RenderPass renderPass);

    public void regenerateGraphicsPipeline(VulkanDevice device, RenderPass renderPass) {
        graphicsPipeline.close();
        closeShaderModules();
        this.graphicsPipeline = createGraphicsPipeline(device, renderPass);
    }

    public DescriptorPool getDescriptorPool() {
        return descriptorPool;
    }

    public DescriptorSetLayout[] getDescriptorSetLayouts() {
        return descriptorSetLayouts;
    }

    public GraphicsPipeline getGraphicsPipeline() {
        return graphicsPipeline;
    }
}
