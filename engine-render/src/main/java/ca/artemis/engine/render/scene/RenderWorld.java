package ca.artemis.engine.render.scene;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import ca.artemis.engine.vulkan.api.commands.SecondaryCommandBuffer;
import ca.artemis.engine.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.engine.vulkan.api.memory.VulkanSampler;
import ca.artemis.engine.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.engine.vulkan.core.ShaderProgram;

/**
 * Static scene geometry and materials consumed by the entity renderer. Game modules implement
 * this interface; the renderer owns camera/environment/pass scheduling and command recording.
 */
public interface RenderWorld extends AutoCloseable {

    int getMeshSetCount();
    int getMaterialCount();
    RenderTexture getMaterial(int index);
    VulkanSampler getSampler();

    float getCenterX();
    float getCenterY();
    float getCenterZ();
    float getWorldSize();

    /** Upload an arbitrary single-mip 2D texture used by renderer-side effects such as sky panoramas. */
    RenderTexture uploadRawTexture(String name, int width, int height, int vkFormat, ByteBuffer data);

    void classify(float[] view, float tanHalfFovY, float aspect, float zNear, float zFar,
                  float camX, float camY, float camZ, int frameIndex);

    void classifyShadow(int frame, int cascade, float[] lightView, float halfExtent, float depthRange,
                        float minRadius, float camX, float camY, float camZ);

    RecordStats record(MemoryStack stack, SecondaryCommandBuffer commandBuffer, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, int passMask);

    RecordStats record(MemoryStack stack, SecondaryCommandBuffer commandBuffer, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, int passMask,
                       int meshBegin, int meshEnd, int meshStride);

    void recordShadow(MemoryStack stack, VkCommandBuffer commandBuffer, GraphicsPipeline pipeline,
                      DescriptorSet[] frameSets, int frame, int cascade, float[] lightViewProjection);

    @Override
    void close() throws Exception;
}
