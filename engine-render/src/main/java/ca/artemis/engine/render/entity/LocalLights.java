package ca.artemis.engine.render.entity;

import java.nio.FloatBuffer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;

/**
 * Authored Gothic 3 point lights decoded by the scene loader. Each frame the nearest lights to the camera
 * are copied into a per-frame storage buffer read by light.frag:
 *   vec4 header (x = count), then 2 vec4 per light: (pos xyz, radius), (rgb, intensity).
 * Selection is distance based with hysteresis. A few slots are reserved for lights that were just evicted,
 * so their intensity fades out over several frames instead of popping at the selection cap.
 */
public class LocalLights implements AutoCloseable {

    public static final int MAX_LIGHTS = Integer.getInteger("artemis.maxLights", 192);
    public static final float MAX_DISTANCE = Float.parseFloat(System.getProperty("artemis.lightDistance", "160"));
    // global intensity multiplier: the authored intensities make torches 2-7x brighter than
    // the sun at close range; scale them to read as warm pools rather than daylight
    private static final float INTENSITY_SCALE = Float.parseFloat(System.getProperty("artemis.lightScale", "0.3"));
    private static final int FLOATS_PER_LIGHT = 8;
    private static final float HYSTERESIS_METRES = Float.parseFloat(System.getProperty("artemis.lightHysteresis", "12"));
    private static final float FADE_PER_SECOND = Float.parseFloat(System.getProperty("artemis.lightFadeRate", "6"));
    private static final int FADE_SLOTS = Math.max(0, Math.min(MAX_LIGHTS / 4, Integer.getInteger("artemis.lightFadeSlots", 16)));
    private static final int TARGET_LIGHTS = Math.max(1, MAX_LIGHTS - FADE_SLOTS);

    private final float[] data; // count * 8
    private final int count;
    private final VulkanBuffer[] buffers;
    private final FloatBuffer[] views;
    private final long[] allocations;
    private final VulkanMemoryAllocator allocator;
    private final long bytes = 16L + MAX_LIGHTS * 32L;

    // scratch for selection and persistent temporal-fade state
    private final int[] selected = new int[TARGET_LIGHTS];
    private final float[] selectedDist = new float[TARGET_LIGHTS];
    private final boolean[] inTarget;
    private final boolean[] nextTarget;
    private final float[] fade;
    private boolean selectionInitialized;
    private long lastUpdateNanos;

    public LocalLights(VulkanMemoryAllocator allocator, int frames, float[] lightData) {
        if (lightData.length % FLOATS_PER_LIGHT != 0) {
            throw new IllegalArgumentException("local light data must contain 8 floats per light, got " + lightData.length);
        }
        this.allocator = allocator;
        count = lightData.length / FLOATS_PER_LIGHT;
        data = lightData.clone();
        inTarget = new boolean[count];
        nextTarget = new boolean[count];
        fade = new float[count];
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
        System.out.println("[lights] " + count + " authored lights, up to " + TARGET_LIGHTS + " selected within " + MAX_DISTANCE
            + " m plus " + FADE_SLOTS + " fade-out slots");
    }

    public VulkanBuffer getBuffer(int frame) { return buffers[frame]; }
    public long getBytes() { return bytes; }

    /** Pick stable nearby lights and upload them for this frame; returns the number uploaded. */
    public int update(int frame, float cx, float cy, float cz) {
        long now = System.nanoTime();
        float dt = lastUpdateNanos == 0 ? 1f / 60f : Math.min(0.25f, (now - lastUpdateNanos) / 1e9f);
        lastUpdateNanos = now;

        int n = 0;
        float worst = Float.MAX_VALUE; // largest hysteresis-adjusted distance currently kept once the list is full
        int worstIdx = -1;
        for (int i = 0; i < count; i++) {
            int o = i * FLOATS_PER_LIGHT;
            float dx = data[o] - cx, dy = data[o + 1] - cy, dz = data[o + 2] - cz;
            float d = (float) Math.sqrt(dx * dx + dy * dy + dz * dz) - data[o + 3];
            if (d > MAX_DISTANCE) continue;
            float rank = d - (inTarget[i] ? HYSTERESIS_METRES : 0f);
            if (n < TARGET_LIGHTS) {
                selected[n] = i; selectedDist[n] = rank; n++;
                if (n == TARGET_LIGHTS) {
                    worst = Float.NEGATIVE_INFINITY;
                    for (int k = 0; k < n; k++) if (selectedDist[k] > worst) { worst = selectedDist[k]; worstIdx = k; }
                }
            } else if (rank < worst) {
                selected[worstIdx] = i; selectedDist[worstIdx] = rank;
                worst = Float.NEGATIVE_INFINITY;
                for (int k = 0; k < n; k++) if (selectedDist[k] > worst) { worst = selectedDist[k]; worstIdx = k; }
            }
        }

        for (int i = 0; i < count; i++) nextTarget[i] = false;
        for (int k = 0; k < n; k++) nextTarget[selected[k]] = true;
        float fadeStep = dt * FADE_PER_SECOND;
        boolean firstSelection = !selectionInitialized;
        selectionInitialized = true;
        for (int i = 0; i < count; i++) {
            fade[i] = nextTarget[i]
                ? (firstSelection ? 1f : Math.min(1f, fade[i] + fadeStep))
                : Math.max(0f, fade[i] - fadeStep);
            inTarget[i] = nextTarget[i];
        }

        FloatBuffer out = views[frame];
        int uploaded = 0;
        for (int k = 0; k < n && uploaded < MAX_LIGHTS; k++) {
            writeLight(out, uploaded++, selected[k], fade[selected[k]]);
        }
        for (int i = 0; i < count && uploaded < MAX_LIGHTS; i++) {
            if (!inTarget[i] && fade[i] > 0f) writeLight(out, uploaded++, i, fade[i]);
        }
        out.put(0, uploaded);
        Vma.vmaFlushAllocation(allocator.getHandle(), allocations[frame], 0, VK11.VK_WHOLE_SIZE);
        return uploaded;
    }

    private void writeLight(FloatBuffer out, int slot, int light, float intensityFade) {
        int o = light * FLOATS_PER_LIGHT;
        int w = 4 + slot * 8;
        out.put(w, data[o]); out.put(w + 1, data[o + 1]); out.put(w + 2, data[o + 2]); out.put(w + 3, data[o + 3]);
        out.put(w + 4, data[o + 4]); out.put(w + 5, data[o + 5]); out.put(w + 6, data[o + 6]);
        out.put(w + 7, data[o + 7] * INTENSITY_SCALE * intensityFade);
    }

    public void close() {
        for (int f = 0; f < buffers.length; f++) {
            Vma.vmaUnmapMemory(allocator.getHandle(), allocations[f]);
            buffers[f].close();
        }
    }
}
