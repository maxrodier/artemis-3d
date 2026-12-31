package ca.artemis.game.world;

import java.io.IOException;
import java.nio.ByteBuffer;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkQueue;

import ca.artemis.vulkan.api.commands.CommandBufferUtils;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.game.assets.Ximg;

/**
 * Texture uploads for the original-archive world path. Original compressed .ximg mip
 * chains are uploaded without transcoding; small generated/raw textures are used for
 * fallback materials, tree impostor cards, and renderer placeholders. Writes into the
 * shared {@link WorldMaterials} tables.
 */
public class WorldTextures {

    private final VulkanDevice device;
    private final VulkanMemoryAllocator allocator;
    private final VkQueue graphicsQueue;
    private final GpuUploader uploader;
    private final WorldMaterials mats;

    public WorldTextures(VulkanDevice device, VulkanMemoryAllocator allocator, VkQueue graphicsQueue,
                         GpuUploader uploader, WorldMaterials mats) {
        this.device = device;
        this.allocator = allocator;
        this.graphicsQueue = graphicsQueue;
        this.uploader = uploader;
        this.mats = mats;
    }

    /**
     * Uploads an original .ximg mip chain without decompressing, recompressing
     * or regenerating any texel data. DXT1/3/5 map to Vulkan BC1/2/3; the raw
     * A8R8G8B8 variant maps to B8G8R8A8 because D3D stores little-endian BGRA bytes. Diffuse ximg data is exposed through sRGB views, matching Adanos's scene-linear material pipeline.
     */
    public Material uploadTextureXimg(String name, Ximg ximg) throws IOException {
        return uploadTextureXimg(name, ximg, true);
    }

    /** Uploads an ximg with explicit colour-space treatment; normal maps must be linear. */
    public Material uploadTextureXimg(String name, Ximg ximg, boolean srgb) throws IOException {
        int vkFormat;
        switch (ximg.format()) {
            case DXT1: vkFormat = srgb ? VK11.VK_FORMAT_BC1_RGBA_SRGB_BLOCK : VK11.VK_FORMAT_BC1_RGBA_UNORM_BLOCK; break;
            case DXT3: vkFormat = srgb ? VK11.VK_FORMAT_BC2_SRGB_BLOCK : VK11.VK_FORMAT_BC2_UNORM_BLOCK; break;
            case DXT5: vkFormat = srgb ? VK11.VK_FORMAT_BC3_SRGB_BLOCK : VK11.VK_FORMAT_BC3_UNORM_BLOCK; break;
            case A8R8G8B8: vkFormat = srgb ? VK11.VK_FORMAT_B8G8R8A8_SRGB : VK11.VK_FORMAT_B8G8R8A8_UNORM; break;
            default: throw new IOException("unsupported ximg format " + ximg.format());
        }
        int mipLevels = ximg.mipCount();
        VulkanImage image = new VulkanImage.Builder()
            .setExtentWidth(ximg.width()).setExtentHeight(ximg.height())
            .setMipLevels(mipLevels)
            .setFormat(vkFormat)
            .setUsage(VK11.VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);

        CommandBufferUtils.transitionImageLayout(device, graphicsQueue, uploader.pool(), image, vkFormat,
            VK11.VK_IMAGE_LAYOUT_UNDEFINED, VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, mipLevels);

        int payloadSize = ximg.mipPayloadSize();
        VulkanBuffer staging = new VulkanBuffer.Builder()
            .setLength(payloadSize).setSize(1)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
            .setMemoryIntent(MemoryIntent.STAGING_UPLOAD)
            .build(allocator);
        PointerBuffer pp = MemoryUtil.memAllocPointer(1);
        Vma.vmaMapMemory(allocator.getHandle(), staging.getAllocationHandle(), pp);
        ByteBuffer data = pp.getByteBuffer(0, payloadSize);
        byte[] payload = new byte[payloadSize];
        ximg.copyMipPayload(payload, 0);
        data.put(payload);
        Vma.vmaUnmapMemory(allocator.getHandle(), staging.getAllocationHandle());
        MemoryUtil.memFree(pp);

        long[] offsets = new long[mipLevels];
        for (int i = 0; i < mipLevels; i++) offsets[i] = ximg.levels().get(i).offset() - ximg.dataStart();
        CommandBufferUtils.copyBufferToImageMipChain(device, graphicsQueue, uploader.pool(), staging, image,
            ximg.width(), ximg.height(), mipLevels, offsets);
        staging.close();

        CommandBufferUtils.transitionImageLayout(device, graphicsQueue, uploader.pool(), image, vkFormat,
            VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, mipLevels);

        VulkanImageView view = new VulkanImageView.Builder()
            .setImage(image.getHandle())
            .setFormat(vkFormat)
            .setLevelCount(mipLevels)
            .build(device);
        Material material = new Material();
        material.name = name;
        material.image = image;
        material.view = view;
        return material;
    }

    /** Upload an arbitrary single-mip 2D texture (e.g. RGB9E5 sky panoramas); freed in close(). */
    public Material uploadRawTexture(String name, int w, int h, int vkFormat, ByteBuffer data) {
        VulkanImage image = new VulkanImage.Builder()
            .setExtentWidth(w).setExtentHeight(h).setMipLevels(1).setFormat(vkFormat)
            .setUsage(VK11.VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);
        CommandBufferUtils.transitionImageLayout(device, graphicsQueue, uploader.pool(), image, vkFormat,
            VK11.VK_IMAGE_LAYOUT_UNDEFINED, VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1);
        int bytes = data.remaining();
        VulkanBuffer staging = new VulkanBuffer.Builder()
            .setLength(bytes / 4).setSize(4)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
            .setMemoryIntent(MemoryIntent.STAGING_UPLOAD)
            .build(allocator);
        PointerBuffer pp = MemoryUtil.memAllocPointer(1);
        Vma.vmaMapMemory(allocator.getHandle(), staging.getAllocationHandle(), pp);
        pp.getByteBuffer(0, bytes).put(data);
        Vma.vmaUnmapMemory(allocator.getHandle(), staging.getAllocationHandle());
        MemoryUtil.memFree(pp);
        CommandBufferUtils.copyBufferToImage(device, graphicsQueue, uploader.pool(), staging, image, w, h);
        staging.close();
        CommandBufferUtils.transitionImageLayout(device, graphicsQueue, uploader.pool(), image, vkFormat,
            VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 1);
        VulkanImageView view = new VulkanImageView.Builder()
            .setImage(image.getHandle()).setFormat(vkFormat).setLevelCount(1).build(device);
        Material mt = new Material();
        mt.name = name; mt.image = image; mt.view = view;
        mats.extraTextures.add(mt);
        return mt;
    }

    public Material uploadTextureData(String name, int w, int h, ByteBuffer rgba) {
        return uploadTextureData(name, w, h, rgba, VK11.VK_FORMAT_R8G8B8A8_UNORM, 32 - Integer.numberOfLeadingZeros(Math.max(w, h)));
    }

    /** Same upload with an explicit format and mip count (tree impostor atlases are sRGB with a short chain). */
    public Material uploadTextureData(String name, int w, int h, ByteBuffer rgba, int vkFormat, int mipLevels) {
        VulkanImage image = new VulkanImage.Builder()
            .setExtentWidth(w).setExtentHeight(h)
            .setMipLevels(mipLevels)
            .setFormat(vkFormat)
            .setUsage(VK11.VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK11.VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);

        CommandBufferUtils.transitionImageLayout(device, graphicsQueue, uploader.pool(), image, vkFormat,
            VK11.VK_IMAGE_LAYOUT_UNDEFINED, VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, mipLevels);

        VulkanBuffer staging = new VulkanBuffer.Builder()
            .setLength(w * h).setSize(4)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
            .setMemoryIntent(MemoryIntent.STAGING_UPLOAD)
            .build(allocator);
        PointerBuffer pp = MemoryUtil.memAllocPointer(1);
        Vma.vmaMapMemory(allocator.getHandle(), staging.getAllocationHandle(), pp);
        ByteBuffer data = pp.getByteBuffer(0, w * h * 4);
        data.put(rgba);
        Vma.vmaUnmapMemory(allocator.getHandle(), staging.getAllocationHandle());
        MemoryUtil.memFree(pp);

        CommandBufferUtils.copyBufferToImage(device, graphicsQueue, uploader.pool(), staging, image, w, h);
        staging.close();

        CommandBufferUtils.generateMipmaps(device, graphicsQueue, uploader.pool(), image, w, h, mipLevels);

        VulkanImageView view = new VulkanImageView.Builder()
            .setImage(image.getHandle())
            .setFormat(vkFormat)
            .setLevelCount(mipLevels)
            .build(device);

        Material mt = new Material();
        mt.name = name; mt.image = image; mt.view = view;
        return mt;
    }
}
