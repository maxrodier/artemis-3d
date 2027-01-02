package ca.artemis.engine.render.scene;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;

import ca.artemis.vulkan.api.commands.SecondaryCommandBuffer;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.engine.render.vulkan.ShaderProgram;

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

    /** Authored local point lights as 8 floats per light: position xyz, radius, rgb, intensity. */
    default float[] getLocalLightData() { return new float[0]; }

    /** Optional world-specific high-detail coverage mask used only by low-poly backdrop clipping. */
    default RenderTexture getBackdropCoverageTexture() { return null; }

    /** Occupancy of the visible-instance compaction stream, if the implementation uses one. */
    default InstanceStreamStats getVisibleInstanceStreamStats() { return InstanceStreamStats.empty(); }

    /** Number of shadow cascade caster streams exposed through {@link #getShadowInstanceStreamStats(int)}. */
    default int getShadowInstanceStreamCount() { return 0; }

    /** Occupancy of one shadow-cascade caster stream, if the implementation uses bounded streams. */
    default InstanceStreamStats getShadowInstanceStreamStats(int cascade) { return InstanceStreamStats.empty(); }

    /** Upload an arbitrary single-mip 2D texture used by renderer-side effects such as sky panoramas. */
    RenderTexture uploadRawTexture(String name, int width, int height, int vkFormat, ByteBuffer data);

    void classify(float[] view, float tanHalfFovY, float aspect, float zNear, float zFar,
                  float camX, float camY, float camZ, int frameIndex);

    void classifyShadow(int frame, int cascade, float[] lightView, float halfExtent, float nearDepth, float farDepth,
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
