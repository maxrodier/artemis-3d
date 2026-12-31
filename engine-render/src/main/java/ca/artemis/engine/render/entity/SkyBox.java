package ca.artemis.engine.render.entity;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.vulkan.api.context.VulkanDevice;
import ca.artemis.engine.vulkan.api.memory.VulkanImageView;
import ca.artemis.engine.vulkan.api.memory.VulkanSampler;
import ca.artemis.engine.render.scene.RenderWorld;

/**
 * Equirectangular HDR sky panoramas (assets/cooked/sky/*.sky, made by tools-cook SkyCook).
 * Loads the seven panoramas in the fixed order used by light.frag (bindings 8..14).
 */
public class SkyBox {

    /** shader binding order; must match light.frag sky0..sky7 and Environment keyframes; index 7 (overcast) is blended in by weather */
    public static final String[] NAMES = {"night", "sunrise", "mid_morning", "noon", "late_afternoon", "sunset", "dusk_1", "overcast"};

    public final boolean available;
    public final VulkanImageView[] views = new VulkanImageView[NAMES.length];
    public final float[] lightAzimuth = new float[NAMES.length];   // radians, panorama-space azimuth of its sun / moon
    public final float[] lightElevation = new float[NAMES.length]; // radians
    public final float[][] horizon = new float[NAMES.length][3];   // exposed horizon radiance
    public final float[] exposure = new float[NAMES.length];
    public final VulkanSampler sampler;

    public SkyBox(VulkanDevice device, RenderWorld world, String cookedDir) {
        boolean ok = true;
        for (String n : NAMES) ok &= Files.exists(Path.of(cookedDir, "sky", n + ".sky"));
        available = ok;
        sampler = new VulkanSampler.Builder()
            .setAddressModeU(VK11.VK_SAMPLER_ADDRESS_MODE_REPEAT)
            .setAddressModeV(VK11.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
            .setMaxLod(0)
            .build(device);
        for (int i = 0; i < NAMES.length; i++) {
            try {
                if (available) load(i, Path.of(cookedDir, "sky", NAMES[i] + ".sky"), world);
                else views[i] = placeholder(world, i);
            } catch (IOException e) {
                throw new RuntimeException("failed to load sky " + NAMES[i], e);
            }
        }
        if (!available) System.out.println("[sky] no cooked skies in " + cookedDir + "/sky - flat sky colour");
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

    private void load(int i, Path file, RenderWorld world) throws IOException {
        try (FileChannel ch = FileChannel.open(file)) {
            MappedByteBuffer map = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
            map.order(ByteOrder.LITTLE_ENDIAN);
            if (map.getInt(0) != 0x31594B53) throw new IOException("bad sky magic " + file);
            int w = map.getInt(4), h = map.getInt(8);
            lightAzimuth[i] = map.getFloat(12);
            lightElevation[i] = map.getFloat(16);
            for (int c = 0; c < 3; c++) horizon[i][c] = map.getFloat(20 + c * 4);
            exposure[i] = map.getFloat(32);
            ByteBuffer pixels = MemoryUtil.memAlloc(w * h * 4);
            try {
                map.position(36);
                pixels.put(map).flip();
                views[i] = world.uploadRawTexture("sky_" + NAMES[i], w, h, VK11.VK_FORMAT_E5B9G9R9_UFLOAT_PACK32, pixels).getView();
            } finally {
                MemoryUtil.memFree(pixels);
            }
        }
    }

    public void destroy(VulkanDevice device) {
        sampler.destroy(device);
    }
}
