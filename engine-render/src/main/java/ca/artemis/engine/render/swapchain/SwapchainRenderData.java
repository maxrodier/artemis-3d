package ca.artemis.engine.render.swapchain;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.render.RenderData;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorType;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.engine.render.vulkan.mesh.Quad;
import ca.artemis.engine.render.vulkan.mesh.Vertex.VertexKind;
import ca.artemis.engine.render.ArtemisRenderingEngine;

public class SwapchainRenderData extends RenderData {

    private final VulkanContext context;
    private final SwapchainRenderer swapchainRenderer;

    private Quad quad;
    private List<VulkanSampler> textureSamplers;
    private List<DescriptorSet> descriptorSets;

    public SwapchainRenderData(VulkanContext context, SwapchainRenderer swapchainRenderer) {
        this.context = context;
        this.swapchainRenderer = swapchainRenderer;
        this.quad = new Quad(context, VertexKind.POS_UV);
        createTextureSamplers(context.getDevice());
        createDescriptorSets(context, swapchainRenderer);
    }

    private void createTextureSamplers(VulkanDevice device) {
        textureSamplers = new ArrayList<>();

        for(int i = 0; i < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            VulkanSampler textureSampler = new VulkanSampler.Builder()
            .setAddressModeU(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .setAddressModeV(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .setAddressModeW(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .build(device);

            textureSamplers.add(textureSampler);
        }
    }

    private void createDescriptorSets(VulkanContext context, SwapchainRenderer swapchainRenderer) {
        try(MemoryStack stack = MemoryStack.stackPush()) {
            descriptorSets = new ArrayList<>();
            for (int i = 0; i < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
                DescriptorSet descriptorSet = new DescriptorSet(context.getDevice(), swapchainRenderer.getShaderProgram().getDescriptorPool(), swapchainRenderer.getShaderProgram().getDescriptorSetLayouts()[0]);
                descriptorSet.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(swapchainRenderer.getRenderSource().getImageView(i), textureSamplers.get(i), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
                descriptorSets.add(descriptorSet);
            }
        }
    }

    //EndTempStuff

    private int imageIndex;

    @Override
    public void update(MemoryStack stack) {
        descriptorSets.get(getFrameIndex()).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(swapchainRenderer.getRenderSource().getImageView(getFrameIndex()), textureSamplers.get(getFrameIndex()), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
    }

    public int getImageIndex() {
        return imageIndex;
    }

    public void setImageIndex(int imageIndex) {
        this.imageIndex = imageIndex;
    }

    public Quad getQuad() {
        return quad;
    }

    public DescriptorSet getDescriptorSet(int index) {
        return descriptorSets.get(index);
    }

    @Override
    public void close() throws Exception {
        for(VulkanSampler textureSampler : textureSamplers) {
            textureSampler.close();
        }
        quad.close();
    }
}
