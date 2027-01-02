package ca.artemis.engine.render.post;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

import org.lwjgl.vulkan.VK11;

import ca.artemis.vulkan.api.commands.CommandBufferUtils;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.framebuffer.FramebufferObject;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.memory.VulkanImageView;

/** SMAA 1x: luma edge detection, blend weight calculation and neighborhood blending. */
class SmaaAntiAliasing extends SpatialAntiAliasing {

    private static final int EDGES_FORMAT = VK11.VK_FORMAT_R8G8_UNORM;
    private static final int WEIGHTS_FORMAT = VK11.VK_FORMAT_R8G8B8A8_UNORM;

    private final RenderPass edgesRenderPass;
    private final RenderPass weightsRenderPass;
    // precomputed tables of the reference implementation, see shaders/aa/smaa/LICENSE.txt
    private final LookupTexture areaTexture;
    private final LookupTexture searchTexture;
    private FramebufferObject edges;
    private FramebufferObject weights;

    SmaaAntiAliasing(VulkanContext context) {
        super(context);
        edgesRenderPass = createClearingRenderPass(EDGES_FORMAT);
        weightsRenderPass = createClearingRenderPass(WEIGHTS_FORMAT);
        areaTexture = new LookupTexture("shaders/aa/smaa/AreaTex.rg8", 160, 560, VK11.VK_FORMAT_R8G8_UNORM, 2);
        searchTexture = new LookupTexture("shaders/aa/smaa/SearchTex.r8", 64, 16, VK11.VK_FORMAT_R8_UNORM, 1);
    }

    @Override
    protected void createPasses(FramebufferObject input, FramebufferObject output) {
        int width = output.getFramebuffer(0).getWidth();
        int height = output.getFramebuffer(0).getHeight();
        edges = createTarget(edgesRenderPass, EDGES_FORMAT, width, height);
        weights = createTarget(weightsRenderPass, WEIGHTS_FORMAT, width, height);
        addPass(edgesRenderPass, edges, "shaders/aa/smaa_edge.vert", "shaders/aa/smaa_edge.frag", input::getImageView);
        addPass(weightsRenderPass, weights, "shaders/aa/smaa_weights.vert", "shaders/aa/smaa_weights.frag",
            edges::getImageView, frame -> areaTexture.view, frame -> searchTexture.view);
        addPass(outputRenderPass, output, "shaders/aa/smaa_blend.vert", "shaders/aa/smaa_blend.frag",
            input::getImageView, weights::getImageView);
    }

    private RenderPass createClearingRenderPass(int format) {
        return new RenderPass.Builder()
            .addColorAttachment(new RenderPass.Attachment()
                .setFormat(format)
                .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_CLEAR)
                .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_STORE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
                .setFinalLayout(VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL))
            .build(context.getDevice());
    }

    private FramebufferObject createTarget(RenderPass renderPass, int format, int width, int height) {
        return new FramebufferObject.Builder()
            .setRenderPass(renderPass)
            .setWidth(width)
            .setHeight(height)
            .setFormat(format)
            .setImageUsage(VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
            .build(context.getDevice(), context.getMemoryAllocator());
    }

    @Override
    protected void release() {
        super.release();
        if (edges != null) edges.close();
        if (weights != null) weights.close();
        edges = null;
        weights = null;
    }

    @Override
    public void close() throws Exception {
        super.close();
        areaTexture.close();
        searchTexture.close();
        edgesRenderPass.close();
        weightsRenderPass.close();
    }

    /** Immutable single-level texture uploaded from a raw classpath resource. */
    private final class LookupTexture implements AutoCloseable {

        private final VulkanImage image;
        private final VulkanImageView view;

        private LookupTexture(String resource, int width, int height, int format, int bytesPerPixel) {
            byte[] data = readResource(resource);
            if (data.length != width * height * bytesPerPixel) {
                throw new IllegalStateException(resource + " has " + data.length + " bytes");
            }
            VulkanDevice device = context.getDevice();
            image = new VulkanImage.Builder()
                .setExtentWidth(width).setExtentHeight(height).setMipLevels(1).setFormat(format)
                .setUsage(VK11.VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(context.getMemoryAllocator());
            VulkanBuffer staging = new VulkanBuffer.Builder()
                .setLength(1).setSize(data.length)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                .setMemoryIntent(MemoryIntent.STAGING_UPLOAD)
                .build(context.getMemoryAllocator());
            staging.map().put(data);
            staging.flush(0, data.length);
            staging.unmap();
            CommandBufferUtils.transitionImageLayout(device, device.getGraphicsQueue(), context.getCommandPool(), image, format,
                VK11.VK_IMAGE_LAYOUT_UNDEFINED, VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 1);
            CommandBufferUtils.copyBufferToImage(device, device.getGraphicsQueue(), context.getCommandPool(), staging, image, width, height);
            CommandBufferUtils.transitionImageLayout(device, device.getGraphicsQueue(), context.getCommandPool(), image, format,
                VK11.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 1);
            staging.close();
            view = new VulkanImageView.Builder().setImage(image.getHandle()).setFormat(format).setLevelCount(1).build(device);
        }

        private byte[] readResource(String resource) {
            try (InputStream stream = ClassLoader.getSystemResourceAsStream(resource)) {
                if (stream == null) throw new IOException("Resource not found: " + resource);
                return stream.readAllBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public void close() {
            view.close();
            image.close();
        }
    }
}
