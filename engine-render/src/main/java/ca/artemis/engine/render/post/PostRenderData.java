package ca.artemis.engine.render.post;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.vulkan.api.context.VulkanContext;
import ca.artemis.engine.vulkan.api.context.VulkanDevice;
import ca.artemis.engine.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.engine.vulkan.api.framebuffer.FramebufferObject;
import ca.artemis.engine.vulkan.api.memory.VulkanSampler;
import ca.artemis.engine.vulkan.core.mesh.Quad;
import ca.artemis.engine.vulkan.core.mesh.Vertex.VertexKind;
import ca.artemis.engine.render.RenderData;
import ca.artemis.engine.render.ArtemisRenderingEngine;
import ca.artemis.engine.render.entity.EntityRenderer;

/** Per-frame input descriptors and fullscreen geometry for the post chain. */
public class PostRenderData extends RenderData {

    private final Quad quad;
    private final List<VulkanSampler> textureSamplers = new ArrayList<>();
    private final List<DescriptorSet> brightSets = new ArrayList<>();
    private final List<DescriptorSet> blurASets = new ArrayList<>();
    private final List<DescriptorSet> blurBSets = new ArrayList<>();
    private final List<DescriptorSet> downsampleSets = new ArrayList<>();
    private final List<DescriptorSet> blurCSets = new ArrayList<>();
    private final List<DescriptorSet> blurDSets = new ArrayList<>();
    private final List<DescriptorSet> compositeSets = new ArrayList<>();

    private final VulkanContext context;
    private final EntityRenderer entityRenderer;
    private final PostRenderer postRenderer;

    private FramebufferObject boundScene;
    private FramebufferObject boundBloomA;
    private FramebufferObject boundBloomB;
    private FramebufferObject boundBloomC;
    private FramebufferObject boundBloomD;

    public PostRenderData(VulkanContext context, EntityRenderer entityRenderer, PostRenderer postRenderer) {
        this.context = context;
        this.entityRenderer = entityRenderer;
        this.postRenderer = postRenderer;
        this.quad = new Quad(context, VertexKind.POS_UV);
        createTextureSamplers(context.getDevice());
        createDescriptorSets(context, postRenderer);
    }

    private void createTextureSamplers(VulkanDevice device) {
        for (int i = 0; i < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            textureSamplers.add(new VulkanSampler.Builder()
                .setAddressModeU(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .setAddressModeV(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .setAddressModeW(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .build(device));
        }
    }

    private void createDescriptorSets(VulkanContext context, PostRenderer postRenderer) {
        PostShaderProgram program = postRenderer.getShaderProgram();
        for (int i = 0; i < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            brightSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[0]));
            blurASets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[0]));
            blurBSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[0]));
            downsampleSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[0]));
            blurCSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[0]));
            blurDSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[0]));
            compositeSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[1]));
        }
        refreshTargets(context);
    }

    /**
     * Post inputs point at renderer-owned images. Rebind all frame slots whenever
     * resize regeneration replaced any of those framebuffer objects.
     */
    private void refreshTargets(VulkanContext context) {
        FramebufferObject scene = entityRenderer.getFramebufferObject();
        FramebufferObject bloomA = postRenderer.getBloomTargetA();
        FramebufferObject bloomB = postRenderer.getBloomTargetB();
        FramebufferObject bloomC = postRenderer.getBloomTargetC();
        FramebufferObject bloomD = postRenderer.getBloomTargetD();
        if (scene == boundScene && bloomA == boundBloomA && bloomB == boundBloomB && bloomC == boundBloomC && bloomD == boundBloomD) return;

        for (int i = 0; i < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            VulkanSampler sampler = textureSamplers.get(i);
            brightSets.get(i).updateDescriptorImageBuffer(context.getDevice(), scene.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            blurASets.get(i).updateDescriptorImageBuffer(context.getDevice(), bloomA.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            blurBSets.get(i).updateDescriptorImageBuffer(context.getDevice(), bloomB.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            downsampleSets.get(i).updateDescriptorImageBuffer(context.getDevice(), bloomA.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            blurCSets.get(i).updateDescriptorImageBuffer(context.getDevice(), bloomC.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            blurDSets.get(i).updateDescriptorImageBuffer(context.getDevice(), bloomD.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            compositeSets.get(i).updateDescriptorImageBuffer(context.getDevice(), scene.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 0, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            compositeSets.get(i).updateDescriptorImageBuffer(context.getDevice(), bloomA.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 1, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
            compositeSets.get(i).updateDescriptorImageBuffer(context.getDevice(), bloomC.getImageView(i), sampler,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 2, VK11.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        }
        boundScene = scene;
        boundBloomA = bloomA;
        boundBloomB = bloomB;
        boundBloomC = bloomC;
        boundBloomD = bloomD;
    }

    @Override
    public void update(MemoryStack stack) {
        postRenderer.getinFlightFences().get(getFrameIndex()).waitFor(stack, context.getDevice());
        postRenderer.getinFlightFences().get(getFrameIndex()).reset(stack, context.getDevice());
        refreshTargets(context);
    }

    public Quad getQuad() {
        return quad;
    }

    public DescriptorSet getBrightSet(int index) {
        return brightSets.get(index);
    }

    public DescriptorSet getBlurASet(int index) {
        return blurASets.get(index);
    }

    public DescriptorSet getBlurBSet(int index) {
        return blurBSets.get(index);
    }

    public DescriptorSet getDownsampleSet(int index) {
        return downsampleSets.get(index);
    }

    public DescriptorSet getBlurCSet(int index) {
        return blurCSets.get(index);
    }

    public DescriptorSet getBlurDSet(int index) {
        return blurDSets.get(index);
    }

    public DescriptorSet getCompositeSet(int index) {
        return compositeSets.get(index);
    }

    @Override
    public void close() throws Exception {
        for (VulkanSampler textureSampler : textureSamplers) {
            textureSampler.destroy(context.getDevice());
        }
        quad.destroy(context.getMemoryAllocator());
    }
}
