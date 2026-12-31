package ca.artemis.engine.render.entity;

import java.nio.ByteBuffer;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.vulkan.api.memory.VulkanSampler;
import ca.artemis.engine.render.scene.RenderWorld;

/**
 * Placeholder sky textures bound for the light-pass descriptor layout. The renderer's supported
 * sky path is the procedural atmosphere LUT implementation; baked panorama files are not used.
 */
public class SkyBox implements AutoCloseable {

    /** Shader binding order retained for the light-pass descriptor layout. */
    public static final String[] NAMES = {"night", "sunrise", "mid_morning", "noon", "late_afternoon", "sunset", "dusk_1", "overcast"};

    public final boolean available = false;
    public final VulkanImageView[] views = new VulkanImageView[NAMES.length];
    public final float[] lightAzimuth = new float[NAMES.length];
    public final float[] lightElevation = new float[NAMES.length];
    public final float[][] horizon = new float[NAMES.length][3];
    public final float[] exposure = new float[NAMES.length];
    public final VulkanSampler sampler;

    public SkyBox(VulkanDevice device, RenderWorld world) {
        sampler = new VulkanSampler.Builder()
            .setAddressModeU(VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT)
            .setAddressModeV(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .setMaxLod(0)
            .build(device);
        exposure[7] = 1f;
        for (int i = 0; i < NAMES.length; i++) views[i] = placeholder(world, i);
    }

    private VulkanImageView placeholder(RenderWorld world, int i) {
        ByteBuffer b = MemoryUtil.memAlloc(4);
        b.putInt(0, 0);
        try {
            return world.uploadRawTexture("sky_placeholder", 1, 1, VK11.VK_FORMAT_E5B9G9R9_UFLOAT_PACK32, b).getView();
        } finally {
            MemoryUtil.memFree(b);
        }
    }

    public void close() {
        sampler.close();
    }
}
