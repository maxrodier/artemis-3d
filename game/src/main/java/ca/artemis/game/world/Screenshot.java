package ca.artemis.game.world;

import ca.artemis.engine.render.entity.EntityRenderData;
import ca.artemis.engine.render.world.FlyCamera;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.Path;

import javax.imageio.ImageIO;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkSubmitInfo;

import ca.artemis.engine.ArtemisEngine;
import ca.artemis.engine.render.post.PostRenderer;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.commands.PrimaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.engine.render.ArtemisRenderingEngine;

/**
 * Captures the post renderer's composited framebuffer (R16G16B16A16_SFLOAT) into a
 * PNG. The swapchain pass copies this image to an sRGB surface, so clamping
 * to [0,1] + sRGB encode reproduces what appears on screen.
 */
public class Screenshot {

    /** Capture the current composited frame into {@code path}. */
    public static void captureWorld(VulkanContext context, ArtemisRenderingEngine renderingEngine, String path) {
        try {
            PostRenderer pr = renderingEngine.getPostRenderer();
            int fi = pr.getRenderData().getFrameIndex();
            VulkanImage image = pr.getFramebufferObject().getImage(fi);
            capture(context, renderingEngine, image.getHandle(), image.getWidth(), image.getHeight(), path);
            System.out.println("[screenshot] written to " + path);
        } catch (Exception e) {
            System.out.println("[screenshot] failed: " + e);
            e.printStackTrace();
        }
    }

    private static void capture(VulkanContext context, ArtemisRenderingEngine renderingEngine, long image, int width, int height, String path) throws Exception {
        VulkanDevice device = context.getDevice();
        VulkanMemoryAllocator allocator = context.getMemoryAllocator();
        int bytes = width * height * 8; // R16G16B16A16_SFLOAT = 8 bytes/px

        VulkanBuffer staging = new VulkanBuffer.Builder()
            .setLength(1).setSize(bytes)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.HOST_READBACK)
            .build(allocator);

        int queueFamily = context.getPhysicalDevice().getQueueFamilies().get(0).getIndex();
        CommandPool pool = new CommandPool(device, queueFamily, VK11.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);

        try (MemoryStack stack = MemoryStack.stackPush()) {
            PrimaryCommandBuffer cb = new PrimaryCommandBuffer(device, pool);
            cb.beginRecording(stack, VK11.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);

            transitionLayout(stack, cb.getCommandBuffer(), image,
                VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);

            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack)
                .bufferOffset(0)
                .bufferRowLength(0)
                .bufferImageHeight(0)
                .imageOffset(io -> io.set(0, 0, 0))
                .imageExtent(ie -> ie.set(width, height, 1));
            region.imageSubresource().aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT);
            region.imageSubresource().mipLevel(0);
            region.imageSubresource().baseArrayLayer(0);
            region.imageSubresource().layerCount(1);

            VK11.vkCmdCopyImageToBuffer(cb.getCommandBuffer(), image,
                VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, staging.getHandle(), region);

            transitionLayout(stack, cb.getCommandBuffer(), image,
                VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);

            cb.endRecording();

            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                .sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO)
                .pCommandBuffers(stack.callocPointer(1).put(0, cb.getHandle()));
            VK11.vkQueueSubmit(device.getGraphicsQueue(), submitInfo, VK11.VK_NULL_HANDLE);
            VK11.vkQueueWaitIdle(device.getGraphicsQueue());
            cb.close();
        }

        PointerBuffer pp = MemoryUtil.memAllocPointer(1);
        Vma.vmaMapMemory(allocator.getHandle(), staging.getAllocationHandle(), pp);
        ByteBuffer buf = pp.getByteBuffer(0, bytes);

        BufferedImage out = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int o = (y * width + x) * 8;
                float r = halfToFloat(buf.getShort(o));
                float g = halfToFloat(buf.getShort(o + 2));
                float b = halfToFloat(buf.getShort(o + 4));
                out.setRGB(x, y, (toSrgb(r) << 16) | (toSrgb(g) << 8) | toSrgb(b));
            }
        }
        Vma.vmaUnmapMemory(allocator.getHandle(), staging.getAllocationHandle());

        // burn camera state into the image so externally-shared screenshots carry
        // enough info to reproduce the exact view; oracle comparisons disable it
        if(Boolean.parseBoolean(System.getProperty("artemis.screenshotOverlay", "true"))) {
            try {
                EntityRenderData rd = renderingEngine.getEntityRenderer().getRenderData();
                FlyCamera cam = rd.getCamera();
                String line1 = String.format(java.util.Locale.ROOT,
                    "x=%.1f y=%.1f z=%.1f yaw=%.1f pitch=%.1f",
                    cam.posX, cam.posY, cam.posZ,
                    Math.toDegrees(cam.yaw), Math.toDegrees(cam.pitch));
                String line2 = String.format(java.util.Locale.ROOT,
                    "spec: 0,%.1f,%.1f,%.1f,%.1f,%.1f,<outpath>",
                    cam.posX, cam.posY, cam.posZ,
                    Math.toDegrees(cam.yaw), Math.toDegrees(cam.pitch));
                java.awt.Graphics2D g2 = out.createGraphics();
                g2.setFont(new java.awt.Font(java.awt.Font.MONOSPACED, java.awt.Font.BOLD, 22));
                for (int dy = 0; dy < 2; dy++) {
                    String line = dy == 0 ? line1 : line2;
                    int y = 30 + dy * 28;
                    g2.setColor(java.awt.Color.BLACK);
                    for (int ox = -1; ox <= 1; ox++) for (int oy = -1; oy <= 1; oy++) {
                        g2.drawString(line, 12 + ox, y + oy);
                    }
                    g2.setColor(java.awt.Color.WHITE);
                    g2.drawString(line, 12, y);
                }
                g2.dispose();
            } catch (Exception e) {
                System.out.println("[screenshot] overlay failed: " + e);
            }
        }
        MemoryUtil.memFree(pp);

        staging.close();
        pool.close();

        ImageIO.write(out, "png", Path.of(path).toFile());
    }

    private static void transitionLayout(MemoryStack stack, VkCommandBuffer commandBuffer, long image, int oldLayout, int newLayout) {
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack)
            .sType(VK11.VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
            .oldLayout(oldLayout)
            .newLayout(newLayout)
            .srcQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
            .dstQueueFamilyIndex(VK11.VK_QUEUE_FAMILY_IGNORED)
            .image(image);
        barrier.subresourceRange().aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT);
        barrier.subresourceRange().baseMipLevel(0);
        barrier.subresourceRange().levelCount(1);
        barrier.subresourceRange().baseArrayLayer(0);
        barrier.subresourceRange().layerCount(1);

        int srcStage, dstStage, srcAccess, dstAccess;
        if (oldLayout == VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            srcAccess = VK11.VK_ACCESS_SHADER_READ_BIT;
            srcStage = VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
            dstAccess = VK11.VK_ACCESS_TRANSFER_READ_BIT;
            dstStage = VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;
        } else {
            srcAccess = VK11.VK_ACCESS_TRANSFER_READ_BIT;
            srcStage = VK11.VK_PIPELINE_STAGE_TRANSFER_BIT;
            dstAccess = VK11.VK_ACCESS_SHADER_READ_BIT;
            dstStage = VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT;
        }
        barrier.srcAccessMask(srcAccess);
        barrier.dstAccessMask(dstAccess);

        VK11.vkCmdPipelineBarrier(commandBuffer, srcStage, dstStage, 0,
            null, (org.lwjgl.vulkan.VkBufferMemoryBarrier.Buffer) null, barrier);
    }

    private static float halfToFloat(short h) {
        int bits = h & 0xffff;
        int sign = (bits & 0x8000) != 0 ? -1 : 1;
        int exp = (bits >> 10) & 0x1f;
        int man = bits & 0x3ff;
        if (exp == 0) return sign * (float) Math.pow(2, -14) * (man / 1024f);
        if (exp == 31) return man != 0 ? Float.NaN : sign * Float.POSITIVE_INFINITY;
        return sign * (float) Math.pow(2, exp - 15) * (1f + man / 1024f);
    }

    private static int toSrgb(float c) {
        if (!(c > 0f)) return 0; // also catches NaN
        if (c > 1f) c = 1f;
        double s = c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1.0 / 2.4) - 0.055;
        return Math.min(255, (int) (s * 255.0 + 0.5));
    }
}
