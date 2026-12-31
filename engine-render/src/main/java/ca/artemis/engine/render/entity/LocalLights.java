package ca.artemis.engine.render.entity;

import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;

/**
 * Authored Gothic 3 point lights (assets/cooked/lights.clit). Each frame the nearest lights to the camera
 * are copied into a per-frame storage buffer read by light.frag:
 *   vec4 header (x = count), then 2 vec4 per light: (pos xyz, radius), (rgb, intensity).
 * Selection is by distance only (lights behind the camera still light visible pixels near them).
 */
public class LocalLights implements AutoCloseable {

    public static final int MAX_LIGHTS = Integer.getInteger("artemis.maxLights", 192);
    public static final float MAX_DISTANCE = Float.parseFloat(System.getProperty("artemis.lightDistance", "160"));
    // global intensity multiplier: the cooked intensities make torches 2-7x brighter than
    // the sun at close range; scale them to read as warm pools rather than daylight
    private static final float INTENSITY_SCALE = Float.parseFloat(System.getProperty("artemis.lightScale", "0.3"));
    private static final int FLOATS_PER_LIGHT = 8;

    private final float[] data; // count * 8
    private final int count;
    private final VulkanBuffer[] buffers;
    private final FloatBuffer[] views;
    private final long[] allocations;
    private final VulkanMemoryAllocator allocator;
    private final long bytes = 16L + MAX_LIGHTS * 32L;

    // scratch for selection
    private final int[] selected = new int[MAX_LIGHTS];
    private final float[] selectedDist = new float[MAX_LIGHTS];

    public LocalLights(VulkanMemoryAllocator allocator, int frames, String cookedDir) throws IOException {
        this.allocator = allocator;
        Path file = Path.of(cookedDir, "lights.clit");
        if (Files.exists(file)) {
            try (FileChannel ch = FileChannel.open(file)) {
                MappedByteBuffer m = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
                m.order(ByteOrder.LITTLE_ENDIAN);
                if (m.getInt(0) != 0x3154494C) throw new IOException("bad lights magic");
                count = m.getInt(4);
                data = new float[count * FLOATS_PER_LIGHT];
                m.position(8);
                m.asFloatBuffer().get(data);
            }
        } else {
            count = 0;
            data = new float[0];
            System.out.println("[lights] no lights.clit in " + cookedDir);
        }
        buffers = new VulkanBuffer[frames];
        views = new FloatBuffer[frames];
        allocations = new long[frames];
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer pp = stack.callocPointer(1);
            for (int f = 0; f < frames; f++) {
                buffers[f] = new VulkanBuffer.Builder()
                    .setLength(1).setSize((int) bytes)
                    .setBufferUsage(VK11.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .setMemoryIntent(MemoryIntent.HOST_VISIBLE)
                    .build(allocator);
                Vma.vmaMapMemory(allocator.getHandle(), buffers[f].getAllocationHandle(), pp);
                views[f] = pp.getFloatBuffer(0, (int) (bytes / 4));
                allocations[f] = buffers[f].getAllocationHandle();
                views[f].put(0, 0f);
            }
        }
        System.out.println("[lights] " + count + " authored lights, up to " + MAX_LIGHTS + " within " + MAX_DISTANCE + " m per frame");
    }

    public VulkanBuffer getBuffer(int frame) { return buffers[frame]; }
    public long getBytes() { return bytes; }

    /** Pick the nearest lights to the camera and upload them for this frame; returns the number selected. */
    public int update(int frame, float cx, float cy, float cz) {
        int n = 0;
        float worst = Float.MAX_VALUE; // largest distance currently kept once the list is full
        int worstIdx = -1;
        for (int i = 0; i < count; i++) {
            int o = i * FLOATS_PER_LIGHT;
            float dx = data[o] - cx, dy = data[o + 1] - cy, dz = data[o + 2] - cz;
            float d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz) - data[o + 3];
            if (d > MAX_DISTANCE) continue;
            if (n < MAX_LIGHTS) {
                selected[n] = i; selectedDist[n] = d; n++;
                if (n == MAX_LIGHTS) {
                    worst = -1f;
                    for (int k = 0; k < n; k++) if (selectedDist[k] > worst) { worst = selectedDist[k]; worstIdx = k; }
                }
            } else if (d < worst) {
                selected[worstIdx] = i; selectedDist[worstIdx] = d;
                worst = -1f;
                for (int k = 0; k < n; k++) if (selectedDist[k] > worst) { worst = selectedDist[k]; worstIdx = k; }
            }
        }
        FloatBuffer out = views[frame];
        out.put(0, n);
        for (int k = 0; k < n; k++) {
            int o = selected[k] * FLOATS_PER_LIGHT;
            int w = 4 + k * 8;
            out.put(w, data[o]); out.put(w + 1, data[o + 1]); out.put(w + 2, data[o + 2]); out.put(w + 3, data[o + 3]);
            out.put(w + 4, data[o + 4]); out.put(w + 5, data[o + 5]); out.put(w + 6, data[o + 6]); out.put(w + 7, data[o + 7] * INTENSITY_SCALE);
        }
        Vma.vmaFlushAllocation(allocator.getHandle(), allocations[frame], 0, VK11.VK_WHOLE_SIZE);
        return n;
    }

    public void close() {
        for (int f = 0; f < buffers.length; f++) {
            Vma.vmaUnmapMemory(allocator.getHandle(), allocations[f]);
            buffers[f].close();
        }
    }
}
