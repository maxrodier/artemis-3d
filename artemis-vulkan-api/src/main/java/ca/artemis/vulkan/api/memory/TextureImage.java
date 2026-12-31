package ca.artemis.vulkan.api.memory;

import java.nio.ByteBuffer;
import java.util.Objects;

import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkQueue;

import ca.artemis.vulkan.api.lifecycle.NativeResource;
import ca.artemis.vulkan.api.commands.CommandBufferUtils;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;

/**
 * Device-local two-dimensional texture image and its image view.
 * <p>
 * Construction uses synchronous initialization commands. The texture is transitioned to shader-read-only layout before
 * construction completes. The image and image view are owned by this object and must not be closed independently;
 * samplers remain independent resources.
 */
public final class TextureImage extends NativeResource {

    private final VulkanImage image;
    private final VulkanImageView imageView;

    private TextureImage(VulkanImage image, VulkanImageView imageView) {
        this.image = image;
        this.imageView = imageView;
    }

    /**
     * Creates an RGBA8 texture and uploads tightly packed pixels through a temporary staging buffer.
     *
     * @param device logical device
     * @param allocator memory allocator
     * @param queue transfer-capable queue
     * @param commandPool command pool compatible with the queue family
     * @param pixels tightly packed RGBA bytes
     * @param width texture width
     * @param height texture height
     * @param format RGBA8 format compatible with the pixel data
     * @return uploaded texture in shader-read-only layout
     */
    public static TextureImage uploadRgba8(
        VulkanDevice device,
        VulkanMemoryAllocator allocator,
        VkQueue queue,
        CommandPool commandPool,
        ByteBuffer pixels,
        int width,
        int height,
        int format
    ) {
        Objects.requireNonNull(pixels, "pixels");
        if(width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Texture dimensions must be positive");
        }
        if(format != VK11.VK_FORMAT_R8G8B8A8_UNORM && format != VK11.VK_FORMAT_R8G8B8A8_SRGB) {
            throw new IllegalArgumentException("Texture format must be VK_FORMAT_R8G8B8A8_UNORM or VK_FORMAT_R8G8B8A8_SRGB");
        }
        long expected = (long)width * height * 4L;
        if(expected != pixels.remaining()) {
            throw new IllegalArgumentException("RGBA texture pixel data size does not match width * height * 4");
        }

        VulkanImage image = null;
        VulkanImageView imageView = null;
        VulkanBuffer staging = null;
        try {
            image = new VulkanImage.Builder()
                .setExtentWidth(width)
                .setExtentHeight(height)
                .setFormat(format)
                .setUsage(VK11.VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            staging = new VulkanBuffer.Builder()
                .setLength(pixels.remaining())
                .setSize(1)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                .setMemoryIntent(MemoryIntent.STAGING_UPLOAD)
                .build(allocator);
            staging.write(0, pixels);

            VulkanImage uploadImage = image;
            VulkanBuffer uploadStaging = staging;
            CommandBufferUtils.executeOneTimeCommands(device, queue, commandPool, (commandBuffer, stack) -> {
                CommandBufferUtils.recordTransitionImageLayout(commandBuffer, stack, uploadImage, format,
                    VK11.VK_IMAGE_LAYOUT_UNDEFINED, VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1);
                CommandBufferUtils.recordCopyBufferToImage(commandBuffer, stack, uploadStaging, uploadImage, width, height);
                CommandBufferUtils.recordTransitionImageLayout(commandBuffer, stack, uploadImage, format,
                    VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 1);
            });

            imageView = new VulkanImageView.Builder()
                .setImage(image.getHandle())
                .setFormat(format)
                .build(device);
            return new TextureImage(image, imageView);
        } catch(RuntimeException | Error e) {
            if(imageView != null) imageView.close();
            if(image != null) image.close();
            throw e;
        } finally {
            if(staging != null) staging.close();
        }
    }

    public VulkanImage getImage() {
        requireOpen();
        return image;
    }

    public VulkanImageView getImageView() {
        requireOpen();
        return imageView;
    }

    @Override
    protected void closeResource() {
        imageView.close();
        image.close();
    }
}
