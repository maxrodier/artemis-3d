package ca.artemis.engine.render.post;

import java.util.ArrayList;
import java.util.List;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.descriptor.DescriptorType;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.framebuffer.FramebufferObject;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.engine.render.vulkan.mesh.Quad;
import ca.artemis.engine.render.vulkan.mesh.Vertex.VertexKind;
import ca.artemis.engine.render.RenderData;
import ca.artemis.engine.render.ArtemisRenderingEngine;
import ca.artemis.engine.render.entity.EntityRenderer;

/** Per-frame input descriptors and fullscreen geometry for the post chain. */
public class PostRenderData extends RenderData {

    private final Quad quad;
    private final List<VulkanSampler> textureSamplers = new ArrayList<>();
    private final List<VulkanSampler> nearestSamplers = new ArrayList<>();
    private final List<DescriptorSet> brightSets = new ArrayList<>();
    private final List<DescriptorSet> blurASets = new ArrayList<>();
    private final List<DescriptorSet> blurBSets = new ArrayList<>();
    private final List<DescriptorSet> downsampleSets = new ArrayList<>();
    private final List<DescriptorSet> blurCSets = new ArrayList<>();
    private final List<DescriptorSet> blurDSets = new ArrayList<>();
    private final List<DescriptorSet> compositeSets = new ArrayList<>();
    private final List<DescriptorSet> giDownsampleSets = new ArrayList<>();
    private final List<DescriptorSet> giRawSets = new ArrayList<>();
    private final List<DescriptorSet> giBlurASets = new ArrayList<>();
    private final List<DescriptorSet> giBlurBSets = new ArrayList<>();
    private final List<DescriptorSet> giApplySets = new ArrayList<>();

    private final VulkanContext context;
    private final EntityRenderer entityRenderer;
    private final PostRenderer postRenderer;

    private FramebufferObject boundScene;
    private FramebufferObject boundBloomA;
    private FramebufferObject boundBloomB;
    private FramebufferObject boundBloomC;
    private FramebufferObject boundBloomD;
    private FramebufferObject boundGiA;
    private FramebufferObject boundGiB;
    private FramebufferObject boundSceneGI;
    private Object boundEntityRenderData;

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
            nearestSamplers.add(new VulkanSampler.Builder()
                .setMagFilter(VK11.VK_FILTER_NEAREST)
                .setMinFilter(VK11.VK_FILTER_NEAREST)
                .setMipmapMode(VK11.VK_SAMPLER_MIPMAP_MODE_NEAREST)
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
            giDownsampleSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[0]));
            giRawSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[2]));
            giBlurASets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[2]));
            giBlurBSets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[2]));
            giApplySets.add(new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[2]));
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
        FramebufferObject giA = postRenderer.getGiTargetA();
        FramebufferObject giB = postRenderer.getGiTargetB();
        FramebufferObject sceneGI = postRenderer.getGiSceneTarget();
        Object entityData = entityRenderer.getRenderData();
        if (scene == boundScene && bloomA == boundBloomA && bloomB == boundBloomB && bloomC == boundBloomC && bloomD == boundBloomD
            && giA == boundGiA && giB == boundGiB && sceneGI == boundSceneGI && entityData == boundEntityRenderData) return;

        FramebufferObject chainScene = sceneGI;
        for (int i = 0; i < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            VulkanSampler sampler = textureSamplers.get(i);
            brightSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(chainScene.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
            blurASets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(bloomA.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
            blurBSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(bloomB.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
            downsampleSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(bloomA.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
            blurCSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(bloomC.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
            blurDSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(bloomD.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
            compositeSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(chainScene.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
            compositeSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(bloomA.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 1, DescriptorType.COMBINED_IMAGE_SAMPLER);
            compositeSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(bloomC.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 2, DescriptorType.COMBINED_IMAGE_SAMPLER);

            if (entityData != null) {
                giDownsampleSets.get(i).updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(scene.getImageView(i), sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
                updateGiSet(giRawSets.get(i), giB.getImageView(i), giA.getImageView(i), scene, i);
                updateGiSet(giBlurASets.get(i), giA.getImageView(i), giA.getImageView(i), scene, i);
                updateGiSet(giBlurBSets.get(i), giB.getImageView(i), giA.getImageView(i), scene, i);
                updateGiSet(giApplySets.get(i), scene.getImageView(i), giA.getImageView(i), scene, i);
            }
        }
        boundScene = scene;
        boundBloomA = bloomA;
        boundBloomB = bloomB;
        boundBloomC = bloomC;
        boundBloomD = bloomD;
        boundGiA = giA;
        boundGiB = giB;
        boundSceneGI = sceneGI;
        boundEntityRenderData = entityData;
    }

    private void updateGiSet(DescriptorSet set, ca.artemis.vulkan.api.memory.VulkanImageView primaryView,
            ca.artemis.vulkan.api.memory.VulkanImageView giView, FramebufferObject scene, int frame) {
        VulkanSampler linear = textureSamplers.get(frame);
        VulkanSampler nearest = nearestSamplers.get(frame);
        set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(primaryView, linear, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 0, DescriptorType.COMBINED_IMAGE_SAMPLER);
        set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(giView, linear, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 1, DescriptorType.COMBINED_IMAGE_SAMPLER);
        set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(scene.getDepthImageView(frame), nearest, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 2, DescriptorType.COMBINED_IMAGE_SAMPLER);
        set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(scene.getExtraImageView(1, frame), nearest, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 3, DescriptorType.COMBINED_IMAGE_SAMPLER);
        set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(scene.getExtraImageView(0, frame), nearest, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 4, DescriptorType.COMBINED_IMAGE_SAMPLER);
        set.updateDescriptorBuffer(entityRenderer.getRenderData().getUniformBuffer(frame), entityRenderer.getRenderData().getUniformBuffer(frame).getByteSize(), 0, 5, DescriptorType.UNIFORM_BUFFER);
        set.updateDescriptorBuffer(entityRenderer.getRenderData().getAtmosphere().getStateBuffer(frame), ca.artemis.engine.render.entity.AtmosphereLuts.STATE_BYTES, 0, 6, DescriptorType.UNIFORM_BUFFER);
    }

    @Override
    public void update(MemoryStack stack) {
        postRenderer.getinFlightFences().get(getFrameIndex()).waitIndefinitely(stack);
        postRenderer.completeFramebufferCapture(getFrameIndex());
        postRenderer.updateExposureMeter(getFrameIndex(), entityRenderer.getRenderData().getEnvironment());
        postRenderer.getinFlightFences().get(getFrameIndex()).reset(stack);
        refreshTargets(context);
    }

    public float getExposure() {
        return entityRenderer.getRenderData().getEnvironment().exposure;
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

    public DescriptorSet getGiDownsampleSet(int index) {
        return giDownsampleSets.get(index);
    }

    public DescriptorSet getGiRawSet(int index) {
        return giRawSets.get(index);
    }

    public DescriptorSet getGiBlurASet(int index) {
        return giBlurASets.get(index);
    }

    public DescriptorSet getGiBlurBSet(int index) {
        return giBlurBSets.get(index);
    }

    public DescriptorSet getGiApplySet(int index) {
        return giApplySets.get(index);
    }

    @Override
    public void close() throws Exception {
        for (VulkanSampler textureSampler : textureSamplers) {
            textureSampler.close();
        }
        for (VulkanSampler nearestSampler : nearestSamplers) {
            nearestSampler.close();
        }
        quad.close();
    }
}
