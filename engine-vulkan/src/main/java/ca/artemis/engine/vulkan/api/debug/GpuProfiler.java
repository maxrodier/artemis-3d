package ca.artemis.engine.vulkan.api.debug;

import java.nio.LongBuffer;
import java.util.LinkedHashMap;
import java.util.Map;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkQueryPoolCreateInfo;

import ca.artemis.engine.vulkan.api.context.VulkanContext;
import ca.artemis.engine.vulkan.api.context.VulkanDevice;
import ca.artemis.engine.vulkan.api.context.VulkanPhysicalDevice;

/**
 * GPU timestamp instrumentation. One query pool per frame-in-flight slot,
 * SLOTS_PER_FRAME timestamps each. Passes write begin/end timestamps into
 * pre-assigned slots; results are read back non-blocking (availability bit)
 * so in-flight frames never stall the CPU.
 *
 * Slot assignment is by convention: callers pass a slot index; deltas are
 * reported for consecutive pairs registered via registerZone().
 */
public class GpuProfiler implements AutoCloseable {

    public static final int SLOTS_PER_FRAME = 16;

    private static GpuProfiler currentInstance;

    private final VulkanDevice device;
    private final long[] queryPools; // one per frame in flight
    private final float timestampPeriodNanos;
    private final boolean supported;

    private final Map<Integer, String> zoneNames = new LinkedHashMap<>(); // start slot -> name
    private final long[] lastResults = new long[SLOTS_PER_FRAME];
    private final boolean[] lastValid = new boolean[SLOTS_PER_FRAME];
    private final double[] zoneAccumMs = new double[SLOTS_PER_FRAME];
    private final double[] zoneMaxMs = new double[SLOTS_PER_FRAME];
    private int zoneSamples;
    private int reportCounter;
    private int writtenSlotCount; // slots [0, writtenSlotCount) are written every frame
    private final int[] primingSkips; // per-pool: skip readback until the first reset/write cycle completed

    public GpuProfiler(VulkanDevice device, VulkanPhysicalDevice physicalDevice) {
        this.device = device;
        this.timestampPeriodNanos = physicalDevice.getProperties().limits().timestampPeriod();
        this.supported = physicalDevice.getProperties().limits().timestampComputeAndGraphics();

        this.queryPools = new long[VulkanContext.MAX_FRAMES_IN_FLIGHT];
        this.primingSkips = new int[VulkanContext.MAX_FRAMES_IN_FLIGHT];
        java.util.Arrays.fill(primingSkips, 2);
        try(MemoryStack stack = MemoryStack.stackPush()) {
            for(int i = 0; i < queryPools.length; i++) {
                VkQueryPoolCreateInfo createInfo = VkQueryPoolCreateInfo.calloc(stack)
                    .sType(VK11.VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO)
                    .queryType(VK11.VK_QUERY_TYPE_TIMESTAMP)
                    .queryCount(SLOTS_PER_FRAME);
                LongBuffer pQueryPool = stack.callocLong(1);
                if(VK11.vkCreateQueryPool(device.getHandle(), createInfo, null, pQueryPool) != VK11.VK_SUCCESS) {
                    throw new RuntimeException("Failed to create timestamp query pool");
                }
                queryPools[i] = pQueryPool.get(0);
            }
        }
        currentInstance = this;
    }

    public static GpuProfiler instance() {
        return currentInstance;
    }

    /** Register a named zone occupying slots [startSlot, startSlot+1]. */
    public void registerZone(int startSlot, String name) {
        zoneNames.put(startSlot, name);
        writtenSlotCount = Math.max(writtenSlotCount, startSlot + 2);
    }

    /** Must be the first command in the primary command buffer for this frame slot (once per frame). */
    public void cmdReset(VkCommandBuffer commandBuffer, int frameIndex) {
        if(!supported) {
            return;
        }
        VK11.vkCmdResetQueryPool(commandBuffer, queryPools[frameIndex], 0, SLOTS_PER_FRAME);
    }

    public void cmdWriteTimestamp(VkCommandBuffer commandBuffer, int frameIndex, int slot, int pipelineStage) {
        if(!supported) {
            return;
        }
        VK11.vkCmdWriteTimestamp(commandBuffer, pipelineStage, queryPools[frameIndex], slot);
    }

    /**
     * Non-blocking readback for the frame slot being reused. Values are only
     * adopted when the availability bit is set, so results lag by a few frames.
     */
    public void collect(int frameIndex) {
        if(!supported) {
            return;
        }
        // The first collect for a pool happens before its first reset/write cycle
        // completed on the GPU; reading it is a validation error (uninitialized queries).
        if(primingSkips[frameIndex] > 0) {
            primingSkips[frameIndex]--;
            return;
        }
        long pool = queryPools[frameIndex];
        LongBuffer data = MemoryUtil.memAllocLong(SLOTS_PER_FRAME * 2);
        try {
            // Only read the slots actually written each frame: reading
            // never-written (uninitialized) queries is a validation error.
            int queryCount = Math.max(1, writtenSlotCount);
            int result = VK11.vkGetQueryPoolResults(device.getHandle(), pool, 0, queryCount,
                data, 16L, // stride 16 bytes: value + availability
                VK11.VK_QUERY_RESULT_64_BIT | VK11.VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
            if(result == VK11.VK_SUCCESS || result == VK11.VK_NOT_READY) {
                for(int i = 0; i < queryCount; i++) {
                    long value = data.get(i * 2);
                    long availability = data.get(i * 2 + 1);
                    if(availability != 0) {
                        lastResults[i] = value;
                        lastValid[i] = true;
                    }
                }
                for(Map.Entry<Integer, String> zone : zoneNames.entrySet()) {
                    int start = zone.getKey();
                    if(lastValid[start] && lastValid[start + 1]) {
                        double ms = (lastResults[start + 1] - lastResults[start]) * timestampPeriodNanos / 1_000_000.0;
                        zoneAccumMs[start] += ms;
                        zoneMaxMs[start] = Math.max(zoneMaxMs[start], ms);
                    }
                }
                zoneSamples++;
            }
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    /** Print zone timings ~once per second when called once per frame. */
    public void reportThrottled() {
        if(!supported || zoneNames.isEmpty()) {
            return;
        }
        if(++reportCounter < 60) {
            return;
        }
        reportCounter = 0;
        StringBuilder sb = new StringBuilder("[gpu]");
        int samples = Math.max(1, zoneSamples);
        for(Map.Entry<Integer, String> zone : zoneNames.entrySet()) {
            int start = zone.getKey();
            if(lastValid[start] && lastValid[start + 1]) {
                sb.append(' ').append(zone.getValue()).append('=')
                    .append(String.format("%.2f/%.2fms", zoneAccumMs[start] / samples, zoneMaxMs[start]));
                zoneAccumMs[start] = 0;
                zoneMaxMs[start] = 0;
            }
        }
        zoneSamples = 0;
        System.out.println(sb);
    }

    @Override
    public void close() {
        for(long pool : queryPools) {
            VK11.vkDestroyQueryPool(device.getHandle(), pool, null);
        }
    }
}
