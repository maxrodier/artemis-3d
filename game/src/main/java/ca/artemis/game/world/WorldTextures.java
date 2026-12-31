package ca.artemis.game.world;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import javax.imageio.ImageIO;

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
 * Texture uploads for the world: the batch world-material load (cooked BC7 DDS preferred,
 * PNG fallback, shared gray fallback otherwise) plus the individual PNG/DDS/raw upload
 * entry points used by skinned characters and the sky. Writes into the shared
 * {@link WorldMaterials} tables.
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

    public void uploadTextures(java.util.Set<String> matNames, Map<String, String> matToTexture, Map<String, float[]> matBlend,
                               String texturesDir, String cookedDir) {
        ByteBuffer fallbackBuf = ByteBuffer.wrap(new byte[]{(byte)160,(byte)160,(byte)160,(byte)255});
        Material fallback = uploadTextureData("__fallback__", 1, 1, fallbackBuf);
        mats.add(fallback);
        mats.materialIndex.put("__fallback__", 0);

        // water has no real diffuse texture in G3 (shader-driven); normal maps
        // must not be sampled as albedo -> flat blue fallback
        // the fragment shader samples this as a tangent-space ripple normal map
        Material water;
        Path waterNorm = Path.of(texturesDir, "G3_Special_Water_01_Normal_01.png");
        try {
            water = Files.exists(waterNorm) ? uploadTexturePng("__water__", waterNorm) : null;
        } catch (Exception e) {
            water = null;
        }
        if (water == null) {
            ByteBuffer waterBuf = ByteBuffer.wrap(new byte[]{(byte)128,(byte)128,(byte)255,(byte)255});
            water = uploadTextureData("__water__", 1, 1, waterBuf);
        }
        mats.add(water);
        mats.waterMaterialIndex = mats.materials.size() - 1;

        int done = 0;
        for (String name : matNames) {
            String base = matToTexture.get(name);
            String lname = name.toLowerCase(java.util.Locale.ROOT);
            boolean isWater = (lname.contains("water") || lname.contains("rivermesh"))
                && !lname.contains("fall")
                && !lname.contains("lily") && !lname.contains("plant");
            if (isWater) {
                mats.materialIndex.put(name, mats.waterMaterialIndex);
                continue;
            }
            Path dds = base != null ? Path.of(cookedDir, "textures", base + ".dds") : null;
            Path png = base != null ? Path.of(texturesDir, base + ".png") : null;
            Material mt = null;
            if (dds != null && Files.exists(dds)) {
                try {
                    mt = uploadTextureDds(name, dds);
                } catch (Exception e) {
                    System.out.println("[world] dds texture failed " + name + ": " + e);
                }
            }
            if (mt == null && png != null && Files.exists(png)) {
                try {
                    mt = uploadTexturePng(name, png);
                } catch (Exception e) {
                    System.out.println("[world] texture failed " + name + ": " + e);
                }
            }
            if (mt == null) {
                mats.materialIndex.put(name, 0); // share fallback, don't duplicate GPU handles
                continue;
            }
            mats.materialIndex.put(name, mats.materials.size());
            // ground truth from the original .xshmat materials (dumped via g3dit):
            // blendMode 1 = Masked -> alpha test with per-material reference value.
            // everything else is opaque in the mesh pass (alpha is a spec/gloss mask).
            float[] bm = matBlend.get(name);
            if (bm != null && bm[0] == 1f) mt.maskRef = bm[1] / 255f;
            if (bm != null && (bm[0] == 2f || bm[0] == 4f || bm[0] == 5f)) mt.blend = true;
            mats.add(mt);
            if (++done % 50 == 0) System.out.println("[world] textures " + done + "/" + matNames.size());
        }
    }

    /**
     * Uploads a cooked BC7 texture (DDS container, DX10 header, DXGI 98 = BC7_UNORM).
     * Data layout: 148-byte header, then tightly packed mip levels.
     * Matches the legacy UNORM interpretation exactly (no sRGB hardware decode).
     */
    public Material uploadTextureDds(String name, Path dds) throws IOException {
        byte[] fileBytes = Files.readAllBytes(dds);
        ByteBuffer hdr = ByteBuffer.wrap(fileBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        if (fileBytes.length < 148 || hdr.getInt(0) != 0x20534444) throw new IOException("not a DDS");
        if (hdr.getInt(84) != 0x30315844) throw new IOException("no DX10 header"); // 'DX10'
        int dxgi = hdr.getInt(128);
        if (dxgi != 98) throw new IOException("not BC7_UNORM (dxgi=" + dxgi + ")");
        int w = hdr.getInt(16), h = hdr.getInt(12);
        int mipLevels = Math.max(1, hdr.getInt(28));

        long[] offsets = new long[mipLevels];
        long off = 148;
        int mw = w, mh = h;
        for (int i = 0; i < mipLevels; i++) {
            offsets[i] = off;
            off += (long) ((mw + 3) / 4) * ((mh + 3) / 4) * 16;
            mw = Math.max(1, mw / 2);
            mh = Math.max(1, mh / 2);
        }
        if (off > fileBytes.length) throw new IOException("truncated mip data");

        int vkFormat = VK11.VK_FORMAT_BC7_UNORM_BLOCK;
        VulkanImage image = new VulkanImage.Builder()
            .setExtentWidth(w).setExtentHeight(h)
            .setMipLevels(mipLevels)
            .setFormat(vkFormat)
            .setUsage(VK11.VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
            .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
            .build(allocator);

        CommandBufferUtils.transitionImageLayout(device, graphicsQueue, uploader.pool(), image, vkFormat,
            VK11.VK_IMAGE_LAYOUT_UNDEFINED, VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, mipLevels);

        int payloadSize = (int) (off - 148);
        VulkanBuffer staging = new VulkanBuffer.Builder()
            .setLength(payloadSize).setSize(1)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
            .setMemoryIntent(MemoryIntent.STAGING_UPLOAD)
            .build(allocator);
        PointerBuffer pp = MemoryUtil.memAllocPointer(1);
        Vma.vmaMapMemory(allocator.getHandle(), staging.getAllocationHandle(), pp);
        ByteBuffer data = pp.getByteBuffer(0, payloadSize);
        data.put(fileBytes, 148, payloadSize);
        Vma.vmaUnmapMemory(allocator.getHandle(), staging.getAllocationHandle());
        MemoryUtil.memFree(pp);

        // rebase offsets relative to the payload start
        for (int i = 0; i < mipLevels; i++) offsets[i] -= 148;
        CommandBufferUtils.copyBufferToImageMipChain(device, graphicsQueue, uploader.pool(), staging, image,
            w, h, mipLevels, offsets);
        staging.close();

        CommandBufferUtils.transitionImageLayout(device, graphicsQueue, uploader.pool(), image, vkFormat,
            VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, mipLevels);

        VulkanImageView view = new VulkanImageView.Builder()
            .setImage(image.getHandle())
            .setFormat(vkFormat)
            .setLevelCount(mipLevels)
            .build(device);

        Material mt = new Material();
        mt.name = name; mt.image = image; mt.view = view;
        return mt;
    }

    /**
     * Uploads an original .ximg mip chain without decompressing, recompressing
     * or regenerating any texel data. DXT1/3/5 map to Vulkan BC1/2/3; the raw
     * A8R8G8B8 variant maps to B8G8R8A8 because D3D stores little-endian BGRA bytes. Diffuse ximg data is exposed through sRGB views, matching Adanos's scene-linear material pipeline.
     */
    public Material uploadTextureXimg(String name, Ximg ximg) throws IOException {
        int vkFormat;
        switch (ximg.format()) {
            case DXT1: vkFormat = VK11.VK_FORMAT_BC1_RGBA_SRGB_BLOCK; break;
            case DXT3: vkFormat = VK11.VK_FORMAT_BC2_SRGB_BLOCK; break;
            case DXT5: vkFormat = VK11.VK_FORMAT_BC3_SRGB_BLOCK; break;
            case A8R8G8B8: vkFormat = VK11.VK_FORMAT_B8G8R8A8_SRGB; break;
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

    public Material uploadTexturePng(String name, Path png) throws IOException {
        BufferedImage img = ImageIO.read(png.toFile());
        int w = img.getWidth(), h = img.getHeight();
        int[] argb = img.getRGB(0, 0, w, h, null, 0, w);
        ByteBuffer rgba = MemoryUtil.memAlloc(w * h * 4);
        try {
            for (int px : argb) {
                rgba.put((byte) ((px >> 16) & 0xFF));
                rgba.put((byte) ((px >> 8) & 0xFF));
                rgba.put((byte) (px & 0xFF));
                rgba.put((byte) ((px >> 24) & 0xFF));
            }
            rgba.flip();
            return uploadTextureData(name, w, h, rgba);
        } finally {
            MemoryUtil.memFree(rgba);
        }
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
