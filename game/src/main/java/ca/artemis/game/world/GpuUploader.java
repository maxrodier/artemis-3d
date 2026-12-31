package ca.artemis.game.world;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkBufferCopy;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo;

import ca.artemis.engine.vulkan.api.commands.CommandPool;
import ca.artemis.engine.vulkan.api.commands.PrimaryCommandBuffer;
import ca.artemis.engine.vulkan.api.context.VulkanDevice;
import ca.artemis.engine.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.engine.vulkan.api.context.VulkanPhysicalDevice;
import ca.artemis.engine.vulkan.api.memory.VulkanBuffer;

/**
 * Batched GPU upload queue: small CPU-side blobs accumulate here and copy to their
 * device-local buffers in a single command buffer submit per chunk. Also owns the
 * upload command pool used by one-shot texture copies, plus the little-endian
 * cooked-format IO helpers shared by the loaders.
 */
public class GpuUploader {

    /** Flush pending buffer uploads once this many bytes are queued. */
    private static final int UPLOAD_CHUNK_BYTES = 192 * 1024 * 1024;

    private final VulkanDevice device;
    private final VulkanMemoryAllocator allocator;
    private final VkQueue graphicsQueue;
    private final CommandPool uploadPool;

    private static class PendingUpload {
        final VulkanBuffer dst;
        final ByteBuffer data;
        PendingUpload(VulkanBuffer dst, ByteBuffer data) { this.dst = dst; this.data = data; }
    }

    private final List<PendingUpload> pendingUploads = new ArrayList<>();
    private int pendingUploadBytes;

    public GpuUploader(VulkanDevice device, VulkanMemoryAllocator allocator, VkQueue graphicsQueue, VulkanPhysicalDevice phys) {
        this.device = device;
        this.allocator = allocator;
        this.graphicsQueue = graphicsQueue;
        this.uploadPool = new CommandPool(device, phys.getQueueFamilies().get(0).getIndex(), VK11.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
    }

    public CommandPool pool() {
        return uploadPool;
    }

    public void queueUpload(VulkanBuffer dst, ByteBuffer data) {
        pendingUploads.add(new PendingUpload(dst, data));
        pendingUploadBytes += data.remaining();
        if (pendingUploadBytes >= UPLOAD_CHUNK_BYTES) flushUploads();
    }

    /** Copy all queued staging data to GPU buffers with a single command buffer submit. */
    public void flushUploads() {
        if (pendingUploads.isEmpty()) return;

        VulkanBuffer staging = new VulkanBuffer.Builder()
            .setLength(1).setSize(pendingUploadBytes)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
            .setMemoryUsage(Vma.VMA_MEMORY_USAGE_CPU_ONLY)
            .build(allocator);

        PointerBuffer pp = MemoryUtil.memAllocPointer(1);
        Vma.vmaMapMemory(allocator.getHandle(), staging.getAllocationHandle(), pp);
        ByteBuffer stageBuf = pp.getByteBuffer(0, pendingUploadBytes);

        long srcOffset = 0;
        for (PendingUpload u : pendingUploads) {
            int size = u.data.remaining();
            stageBuf.position((int) srcOffset);
            stageBuf.put(u.data);
            srcOffset += size;
        }
        Vma.vmaUnmapMemory(allocator.getHandle(), staging.getAllocationHandle());
        MemoryUtil.memFree(pp);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PrimaryCommandBuffer cb = new PrimaryCommandBuffer(device, uploadPool);
            cb.beginRecording(stack, VK11.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
            srcOffset = 0;
            for (PendingUpload u : pendingUploads) {
                int size = u.data.capacity();
                region.srcOffset(srcOffset).dstOffset(0).size(size);
                cb.copyBufferCmd(staging, u.dst, region);
                srcOffset += size;
                MemoryUtil.memFree(u.data);
            }
            cb.endRecording();

            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .pCommandBuffers(stack.callocPointer(1).put(0, cb.getHandle()));
            VK11.vkQueueSubmit(graphicsQueue, submitInfo, VK11.VK_NULL_HANDLE);
            VK11.vkQueueWaitIdle(graphicsQueue);
            cb.destroy(device, uploadPool);
        }

        staging.destroy(allocator);
        pendingUploads.clear();
        pendingUploadBytes = 0;
    }

    public void destroy() {
        uploadPool.destroy(device);
    }

    // ---------- shared cooked-format IO helpers (little-endian, native-order copies) ----------

    public static java.nio.MappedByteBuffer mapReadOnly(Path path) throws IOException {
        try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(path)) {
            java.nio.MappedByteBuffer mapped = channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY, 0, channel.size());
            mapped.order(java.nio.ByteOrder.LITTLE_ENDIAN);
            return mapped;
        }
    }

    public static String readUtf(ByteBuffer buf) {
        int len = buf.getInt();
        byte[] bytes = new byte[len];
        buf.get(bytes);
        return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
    }

    public static void bulkCopy(ByteBuffer src, ByteBuffer dst, int bytes) {
        int originalLimit = src.limit();
        src.limit(src.position() + bytes);
        dst.put(src);
        dst.flip();
        src.limit(originalLimit);
    }

    public static ByteBuffer toByteBuffer(float[] a) {
        ByteBuffer bb = MemoryUtil.memAlloc(a.length * 4);
        for (float v : a) bb.putFloat(v);
        bb.flip();
        return bb;
    }

    public static ByteBuffer toByteBuffer(byte[] a) {
        ByteBuffer bb = MemoryUtil.memAlloc(a.length);
        bb.put(a);
        bb.flip();
        return bb;
    }

    public static ByteBuffer toByteBuffer(int[] a) {
        ByteBuffer bb = MemoryUtil.memAlloc(a.length * 4);
        for (int v : a) bb.putInt(v);
        bb.flip();
        return bb;
    }
}
