package ca.artemis.engine.render.post;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkSubmitInfo;

import ca.artemis.debug.DebugCaptureFiles;
import ca.artemis.debug.DebugCommandCenter;
import ca.artemis.vulkan.api.commands.CommandBufferUtils;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.commands.PrimaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.context.VulkanPhysicalDevice;
import ca.artemis.engine.render.debug.GpuProfiler;
import ca.artemis.engine.render.debug.VkDebug;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.framebuffer.FramebufferObject;
import ca.artemis.vulkan.api.framebuffer.RenderPass;
import ca.artemis.vulkan.api.framebuffer.SurfaceSupportDetails;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanFramebuffer;
import ca.artemis.vulkan.api.memory.VulkanImage;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.vulkan.api.synchronization.VulkanFence;
import ca.artemis.vulkan.api.synchronization.VulkanSemaphore;
import ca.artemis.engine.render.vulkan.ShaderProgram;
import ca.artemis.engine.render.RenderData;
import ca.artemis.engine.render.Renderer;
import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.engine.render.debug.HdrImageWriter;

/**
 * HDR post chain replacing the old pass-through UI stage: optional deferred
 * screen-space GI/AO, then bright/downsample bloom and full-resolution
 * exposure/bloom/ACES/grading composite. The composite output is what the
 * swapchain pass copies to the screen.
 */
public class PostRenderer extends Renderer<PostRenderData, FramebufferObject, PostShaderProgram> {

    // artemis.exposure is the daylight/base exposure. Environment supplies the time-of-day
    // reference baseline; the meter applies bounded scene-brightness correction around it.
    private static final float BLOOM_STRENGTH = floatProperty("artemis.bloomStrength", 0.0f);
    private static final float BLOOM_THRESHOLD = floatProperty("artemis.bloomThreshold", 1.0f);
    private static final float BLOOM_RADIUS = floatProperty("artemis.bloomRadius", 1.0f);
    private static final float SATURATION = floatProperty("artemis.saturation", 1.05f);
    private static final boolean POST_ENABLED = Boolean.parseBoolean(System.getProperty("artemis.post", "true"));
    private static final boolean GI_ENABLED = Boolean.parseBoolean(System.getProperty("artemis.gi", "true"));
    private static final String AA_MODE = System.getProperty("artemis.aa", "off");
    private static final float GI_RADIUS = floatProperty("artemis.giRadius", 2.5f);
    private static final float GI_STRENGTH = floatProperty("artemis.giStrength", 8.0f);
    private static final float AO_STRENGTH = floatProperty("artemis.aoStrength", 1.0f);
    private static final float DIRECT_AO_SHARE = floatProperty("artemis.directAoShare", 0.15f);
    private static final float DIRECT_GI_SHARE = floatProperty("artemis.directGiShare", 0.45f);
    private static final float GI_DEBUG = floatProperty("artemis.giDebug", 0.0f);
    private static final boolean AUTO_EXPOSURE = Boolean.parseBoolean(System.getProperty("artemis.autoExposure", "true"));
    private static final boolean METERED_EXPOSURE = AUTO_EXPOSURE && Boolean.parseBoolean(System.getProperty("artemis.meteredExposure", "true"));
    private static final int EXPOSURE_METER_WIDTH = 128;
    private static final int EXPOSURE_METER_HEIGHT = 72;
    private static final int EXPOSURE_METER_INTERVAL = 2;
    private static final float EXPOSURE_REFERENCE_DAY_LOG = floatProperty("artemis.exposureReferenceDayLog", -5.088f);
    private static final float EXPOSURE_REFERENCE_NIGHT_LOG = floatProperty("artemis.exposureReferenceNightLog", -10.130f);
    private static final float EXPOSURE_BRIGHTEN_STOPS = floatProperty("artemis.exposureBrightenStops", 1.5f);
    private static final float EXPOSURE_DARKEN_STOPS = floatProperty("artemis.exposureDarkenStops", 1.5f);
    private static final float EXPOSURE_MIN = floatProperty("artemis.minExposure", 1.0f);
    private static final float EXPOSURE_MAX = floatProperty("artemis.maxExposure", 64.0f);
    private static final float EXPOSURE_BRIGHTEN_SECONDS = floatProperty("artemis.exposureBrightenSeconds", 1.5f);
    private static final float EXPOSURE_DARKEN_SECONDS = floatProperty("artemis.exposureDarkenSeconds", 0.6f);
    private static final boolean EXPOSURE_DEBUG = Boolean.getBoolean("artemis.exposureDebug");
    public static final String PARAMETER_EXPOSURE_BRIGHTEN_STOPS = "artemis.exposureBrightenStops";
    public static final String PARAMETER_EXPOSURE_DARKEN_STOPS = "artemis.exposureDarkenStops";
    public static final String PARAMETER_EXPOSURE_BRIGHTEN_SECONDS = "artemis.exposureBrightenSeconds";
    public static final String PARAMETER_EXPOSURE_DARKEN_SECONDS = "artemis.exposureDarkenSeconds";

    private final Renderer<? extends RenderData, ? extends FramebufferObject, ? extends ShaderProgram> renderSource;
    private final List<CommandPool> commandPools = new ArrayList<>();
    private final List<PrimaryCommandBuffer> commandBuffers = new ArrayList<>();
    private FramebufferObject bloomA;
    private FramebufferObject bloomB;
    private FramebufferObject bloomC;
    private FramebufferObject bloomD;
    private FramebufferObject giA;
    private FramebufferObject giB;
    private FramebufferObject sceneGI;
    private final SpatialAntiAliasing antiAliasing; // null when off
    private FramebufferObject antiAliasingInput;
    private final VulkanBuffer[] captureReadbackBuffers = new VulkanBuffer[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
    private final FramebufferCapture[] framebufferCaptures = new FramebufferCapture[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
    private final VulkanBuffer[] exposureReadbackBuffers = new VulkanBuffer[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
    private final boolean[] exposureMeterPending = new boolean[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
    private final int[] exposureMeterWidths = new int[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
    private final int[] exposureMeterHeights = new int[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
    private final ExposureMeter exposureMeter = METERED_EXPOSURE
        ? new ExposureMeter(EXPOSURE_MIN, EXPOSURE_MAX, EXPOSURE_BRIGHTEN_STOPS, EXPOSURE_DARKEN_STOPS,
            EXPOSURE_BRIGHTEN_SECONDS, EXPOSURE_DARKEN_SECONDS)
        : null;
    private long exposureRecordSequence;
    private long exposureMeterUpdates;
    private long exposureLastUpdateNanos;
    private float lastMeasuredMeanLog = Float.NaN;

    public PostRenderer(VulkanContext context,
            Renderer<? extends RenderData, ? extends FramebufferObject, ? extends ShaderProgram> renderSource) {
        super(context, renderSource.getSignalSemaphores());
        this.renderSource = renderSource;
        createCommandPools(context.getDevice(), context.getPhysicalDevice());
        createCommandBuffers(context.getDevice());
        createBloomTargets(context.getDevice(), context.getMemoryAllocator());
        createGiTargets(context.getDevice(), context.getMemoryAllocator());
        createExposureReadbackBuffers(context.getMemoryAllocator());
        // without post the composite output is raw HDR, which spatial AA cannot work on
        antiAliasing = POST_ENABLED ? SpatialAntiAliasing.create(AA_MODE, context) : null;
        createAntiAliasingInput();
    }

    private void createAntiAliasingInput() {
        if (antiAliasing == null) return;
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        antiAliasingInput = createBloomTarget(context.getDevice(), context.getMemoryAllocator(),
            surface.getSurfaceExtent().width(), surface.getSurfaceExtent().height());
        antiAliasing.resize(antiAliasingInput, framebufferObject, renderPass);
    }

    private static float floatProperty(String name, float fallback) {
        return Float.parseFloat(System.getProperty(name, Float.toString(fallback)));
    }

    @Override
    public void close() throws Exception {
        VulkanDevice device = context.getDevice();
        VulkanMemoryAllocator allocator = context.getMemoryAllocator();
        completeAllFramebufferCaptures();
        destroyCaptureReadbackBuffers();
        destroyExposureReadbackBuffers();
        destroyBloomTargets(device, allocator);
        destroyGiTargets(device, allocator);
        if (antiAliasing != null) {
            antiAliasing.close();
            antiAliasingInput.close();
        }
        for (PrimaryCommandBuffer buffer : commandBuffers) buffer.close();
        for (CommandPool pool : commandPools) pool.close();
        super.close();
    }

    @Override
    public void regenerate() {
        completeAllFramebufferCaptures();
        java.util.Arrays.fill(exposureMeterPending, false);
        destroyCaptureReadbackBuffers();
        destroyBloomTargets(context.getDevice(), context.getMemoryAllocator());
        destroyGiTargets(context.getDevice(), context.getMemoryAllocator());
        if (antiAliasing != null) antiAliasingInput.close();
        super.regenerate();
        createBloomTargets(context.getDevice(), context.getMemoryAllocator());
        createGiTargets(context.getDevice(), context.getMemoryAllocator());
        createAntiAliasingInput();
    }

    @Override
    protected RenderPass createRenderPass() {
        VulkanDevice device = context.getDevice();
        return new RenderPass.Builder()
            .addColorAttachment(new RenderPass.Attachment()
                .setFormat(VK11.VK_FORMAT_R16G16B16A16_SFLOAT)
                .setSamples(VK11.VK_SAMPLE_COUNT_1_BIT)
                .setLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStoreOp(VK11.VK_ATTACHMENT_STORE_OP_STORE)
                .setStencilLoadOp(VK11.VK_ATTACHMENT_LOAD_OP_DONT_CARE)
                .setStencilStoreOp(VK11.VK_ATTACHMENT_STORE_OP_DONT_CARE)
                .setInitialLayout(VK11.VK_IMAGE_LAYOUT_UNDEFINED)
                .setFinalLayout(VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL))
            .build(device);
    }

    @Override
    protected FramebufferObject createFramebufferObject() {
        VulkanDevice device = context.getDevice();
        VulkanMemoryAllocator memoryAllocator = context.getMemoryAllocator();
        SurfaceSupportDetails surfaceSupportDetails = context.getSurfaceSupportDetails();

        return new FramebufferObject.Builder()
            .setRenderPass(renderPass)
            .setWidth(surfaceSupportDetails.getSurfaceExtent().width())
            .setHeight(surfaceSupportDetails.getSurfaceExtent().height())
            .setFormat(VK11.VK_FORMAT_R16G16B16A16_SFLOAT)
            .setImageUsage(VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT | VK11.VK_IMAGE_USAGE_STORAGE_BIT | VK11.VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
            .build(device, memoryAllocator);
    }

    @Override
    protected PostShaderProgram createShaderProgram() {
        VulkanDevice device = context.getDevice();
        return new PostShaderProgram(context, renderPass);
    }

    @Override
    protected void createSynchronizationObjects() {
        VulkanDevice device = context.getDevice();
        this.signalSemaphores = new ArrayList<>();
        this.inFlightFences = new ArrayList<>();
        for (int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            signalSemaphores.add(new VulkanSemaphore(device));
            inFlightFences.add(new VulkanFence(device));
        }
    }

    private void createBloomTargets(VulkanDevice device, VulkanMemoryAllocator allocator) {
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        int width = Math.max(1, surface.getSurfaceExtent().width() / 2);
        int height = Math.max(1, surface.getSurfaceExtent().height() / 2);
        bloomA = createBloomTarget(device, allocator, width, height);
        bloomB = createBloomTarget(device, allocator, width, height);
        bloomC = createBloomTarget(device, allocator, Math.max(1, width / 2), Math.max(1, height / 2));
        bloomD = createBloomTarget(device, allocator, Math.max(1, width / 2), Math.max(1, height / 2));
    }

    private void createGiTargets(VulkanDevice device, VulkanMemoryAllocator allocator) {
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        int fullW = Math.max(1, surface.getSurfaceExtent().width());
        int fullH = Math.max(1, surface.getSurfaceExtent().height());
        int halfW = Math.max(1, fullW / 2);
        int halfH = Math.max(1, fullH / 2);
        giA = createBloomTarget(device, allocator, halfW, halfH);
        giB = createBloomTarget(device, allocator, halfW, halfH);
        sceneGI = createBloomTarget(device, allocator, fullW, fullH);
    }

    private void destroyGiTargets(VulkanDevice device, VulkanMemoryAllocator allocator) {
        if (giA != null) giA.close();
        if (giB != null) giB.close();
        if (sceneGI != null) sceneGI.close();
        giA = null;
        giB = null;
        sceneGI = null;
    }

    private FramebufferObject createBloomTarget(VulkanDevice device, VulkanMemoryAllocator allocator, int width, int height) {
        return new FramebufferObject.Builder()
            .setRenderPass(renderPass)
            .setWidth(width)
            .setHeight(height)
            .setFormat(VK11.VK_FORMAT_R16G16B16A16_SFLOAT)
            .setImageUsage(VK11.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK11.VK_IMAGE_USAGE_SAMPLED_BIT | VK11.VK_IMAGE_USAGE_STORAGE_BIT | VK11.VK_IMAGE_USAGE_TRANSFER_SRC_BIT)
            .build(device, allocator);
    }

    private void destroyBloomTargets(VulkanDevice device, VulkanMemoryAllocator allocator) {
        if (bloomA != null) bloomA.close();
        if (bloomB != null) bloomB.close();
        if (bloomC != null) bloomC.close();
        if (bloomD != null) bloomD.close();
        bloomA = null;
        bloomB = null;
        bloomC = null;
        bloomD = null;
    }

    private void createCaptureReadbackBuffer(VulkanMemoryAllocator allocator, int frameIndex, int width, int height) {
        long bytes = (long)width * height * 8;
        captureReadbackBuffers[frameIndex] = new VulkanBuffer.Builder()
            .setLength(1)
            .setSize(bytes)
            .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
            .setMemoryIntent(MemoryIntent.HOST_READBACK)
            .build(allocator);
    }

    private void destroyCaptureReadbackBuffers() {
        for(int i = 0; i < captureReadbackBuffers.length; i++) {
            if(captureReadbackBuffers[i] != null) {
                captureReadbackBuffers[i].close();
                captureReadbackBuffers[i] = null;
            }
        }
    }

    private void createExposureReadbackBuffers(VulkanMemoryAllocator allocator) {
        if(!METERED_EXPOSURE) return;
        long bytes = (long)EXPOSURE_METER_WIDTH * EXPOSURE_METER_HEIGHT * 8;
        for(int i = 0; i < exposureReadbackBuffers.length; i++) {
            exposureReadbackBuffers[i] = new VulkanBuffer.Builder()
                .setLength(1)
                .setSize(bytes)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.HOST_READBACK)
                .build(allocator);
        }
    }

    private void destroyExposureReadbackBuffers() {
        for(int i = 0; i < exposureReadbackBuffers.length; i++) {
            if(exposureReadbackBuffers[i] != null) {
                exposureReadbackBuffers[i].close();
                exposureReadbackBuffers[i] = null;
            }
        }
    }

    /**
     * Arms one explicit framebuffer capture for a frame slot. The copy is recorded into that slot's normal post-chain
     * submission and completed only after the post-chain frame fence has been observed.
     */
    public void prepareFramebufferCapture(DebugCommandCenter.PendingCommand pendingCommand, Path output, long frameNumber, int frameIndex) {
        if(framebufferCaptures[frameIndex] != null) {
            throw new IllegalStateException("A framebuffer capture is already active for frame slot " + frameIndex);
        }
        VulkanFramebuffer outputFramebuffer = framebufferObject.getFramebuffer(frameIndex);
        if(captureReadbackBuffers[frameIndex] == null) {
            createCaptureReadbackBuffer(context.getMemoryAllocator(), frameIndex,
                outputFramebuffer.getWidth(), outputFramebuffer.getHeight());
        }
        framebufferCaptures[frameIndex] = new FramebufferCapture(pendingCommand, output, frameNumber,
            outputFramebuffer.getWidth(), outputFramebuffer.getHeight());
    }

    /**
     * Completes the capture for this frame slot after the corresponding post-chain fence has been observed.
     * The method itself does not perform Vulkan synchronization.
     */
    public void completeFramebufferCapture(int frameIndex) {
        FramebufferCapture capture = framebufferCaptures[frameIndex];
        if(capture == null) {
            return;
        }
        framebufferCaptures[frameIndex] = null;
        try {
            VulkanBuffer readback = captureReadbackBuffers[frameIndex];
            long bytes = (long)capture.width() * capture.height() * 8;
            readback.invalidate(0, bytes);
            ByteBuffer mapped = readback.map();
            try {
                HdrImageWriter.writeR16G16B16A16Png(mapped, capture.width(), capture.height(), capture.output());
            } finally {
                readback.unmap();
            }
            Path metadata = DebugCaptureFiles.writeFramebufferMetadata(capture.output(), capture.frameNumber(),
                capture.width(), capture.height(), VK11.VK_FORMAT_R16G16B16A16_SFLOAT);
            capture.pendingCommand().complete(java.util.List.of(absolutePathString(capture.output()), absolutePathString(metadata)));
        } catch(Exception e) {
            capture.pendingCommand().fail("Framebuffer capture completion failed: " + e.getMessage());
        }
    }

    private void completeAllFramebufferCaptures() {
        for(int i = 0; i < framebufferCaptures.length; i++) {
            completeFramebufferCapture(i);
        }
    }

    private void recordFramebufferCapture(PrimaryCommandBuffer commandBuffer, MemoryStack stack, int frameIndex) {
        FramebufferCapture capture = framebufferCaptures[frameIndex];
        if(capture == null) {
            return;
        }
        VulkanImage image = framebufferObject.getImage(frameIndex);
        CommandBufferUtils.recordTransitionImageLayout(commandBuffer, stack, image, VK11.VK_FORMAT_R16G16B16A16_SFLOAT,
            VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 1);

        VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack)
            .bufferOffset(0)
            .bufferRowLength(0)
            .bufferImageHeight(0)
            .imageOffset(offset -> offset.set(0, 0, 0))
            .imageExtent(extent -> extent.set(capture.width(), capture.height(), 1));
        region.imageSubresource().aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT);
        region.imageSubresource().mipLevel(0);
        region.imageSubresource().baseArrayLayer(0);
        region.imageSubresource().layerCount(1);
        VK11.vkCmdCopyImageToBuffer(commandBuffer.getCommandBuffer(), image.getHandle(),
            VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, captureReadbackBuffers[frameIndex].getHandle(), region);

        CommandBufferUtils.recordTransitionImageLayout(commandBuffer, stack, image, VK11.VK_FORMAT_R16G16B16A16_SFLOAT,
            VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 1);
    }

    private static String absolutePathString(Path path) {
        return path.toAbsolutePath().toString();
    }

    private record FramebufferCapture(DebugCommandCenter.PendingCommand pendingCommand, Path output, long frameNumber,
        int width, int height) {
    }

    public FramebufferObject getBloomTargetA() {
        return bloomA;
    }

    public FramebufferObject getBloomTargetB() {
        return bloomB;
    }

    public FramebufferObject getBloomTargetC() {
        return bloomC;
    }

    public FramebufferObject getBloomTargetD() {
        return bloomD;
    }

    public FramebufferObject getGiTargetA() {
        return giA;
    }

    public FramebufferObject getGiTargetB() {
        return giB;
    }

    public FramebufferObject getGiSceneTarget() {
        return sceneGI;
    }

    public boolean isGiActive() {
        return GI_ENABLED;
    }

    public FramebufferObject getRenderSource() {
        return renderSource.getFramebufferObject();
    }

    @Override
    public void render(MemoryStack stack, VulkanContext context) {
        LongBuffer pWaitSemaphores = stack.callocLong(1);
        pWaitSemaphores.put(0, waitSemaphores.get(renderData.getFrameIndex()).getHandle());

        IntBuffer pWaitDstStageMask = stack.callocInt(1);
        pWaitDstStageMask.put(0, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT | VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT);

        LongBuffer pSignalSemaphores = stack.callocLong(1);
        pSignalSemaphores.put(0, signalSemaphores.get(renderData.getFrameIndex()).getHandle());

        recordCommandBuffer(stack, renderData.getFrameIndex());
        submitPrimaryCommandBuffer(stack, context, pWaitSemaphores, pWaitDstStageMask, pSignalSemaphores,
            inFlightFences.get(renderData.getFrameIndex()), renderData.getFrameIndex());
    }

    private void createCommandPools(VulkanDevice device, VulkanPhysicalDevice physicalDevice) {
        int queueFamilyIndex = physicalDevice.getQueueFamilies().get(0).getIndex();
        for (int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            commandPools.add(new CommandPool(device, queueFamilyIndex, VK11.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT));
        }
    }

    private void createCommandBuffers(VulkanDevice device) {
        for (int i = 0; i < RenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            commandBuffers.add(new PrimaryCommandBuffer(device, commandPools.get(i)));
        }
    }

    private void recordCommandBuffer(MemoryStack stack, int frameIndex) {
        PrimaryCommandBuffer commandBuffer = commandBuffers.get(frameIndex);
        commandBuffer.reset();
        commandBuffer.beginRecording(stack, 0);

        GpuProfiler profiler = GpuProfiler.instance();
        if (profiler != null) {
            profiler.cmdWriteTimestamp(commandBuffer.getCommandBuffer(), frameIndex, 2, VK11.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT);
        }
        VkDebug.beginLabel(commandBuffer.getCommandBuffer(), stack, "post-chain", 0.5f, 0.9f, 0.7f);

        VkClearValue.Buffer clearValues = VkClearValue.calloc(1, stack);
        clearValues.get(0).color().float32(0, 0.0f);
        clearValues.get(0).color().float32(1, 0.0f);
        clearValues.get(0).color().float32(2, 0.0f);
        clearValues.get(0).color().float32(3, 1.0f);

        VulkanFramebuffer giFramebufferA = giA.getFramebuffer(frameIndex);
        VulkanFramebuffer giFramebufferB = giB.getFramebuffer(frameIndex);
        int giW = giFramebufferA.getWidth();
        int giH = giFramebufferA.getHeight();
        boolean giActive = isGiActive();

        if (giActive) {
            // 1. average the lit scene to half resolution; low-frequency surface radiance
            // is what the GI gather should see, not per-texel shading noise.
            commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), giFramebufferB.getHandle(), giW, giH,
                clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
            drawFullscreen(stack, commandBuffer, shaderProgram.getGiSceneDownsamplePipeline(), renderData.getGiDownsampleSet(frameIndex),
                0.0f, 0.0f, 0.0f, 0.0f);
            commandBuffer.endRenderPassCmd();
            barrier(commandBuffer.getCommandBuffer(), stack,
                VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);

            // 2. half-resolution screen-space occlusion/bounce estimate
            commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), giFramebufferA.getHandle(), giW, giH,
                clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
            drawFullscreen(stack, commandBuffer, shaderProgram.getGiPipeline(), renderData.getGiRawSet(frameIndex),
                GI_RADIUS, GI_STRENGTH, AO_STRENGTH, 1.0f);
            commandBuffer.endRenderPassCmd();
            barrier(commandBuffer.getCommandBuffer(), stack,
                VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);

            // 3. horizontal depth/normal-aware GI blur
            commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), giFramebufferB.getHandle(), giW, giH,
                clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
            drawFullscreen(stack, commandBuffer, shaderProgram.getGiBlurPipeline(), renderData.getGiBlurASet(frameIndex),
                1.0f / giW, 0.0f, 0.0f, 0.0f);
            commandBuffer.endRenderPassCmd();
            barrier(commandBuffer.getCommandBuffer(), stack,
                VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_SHADER_READ_BIT,
                VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_SHADER_READ_BIT);

            // 4. vertical depth/normal-aware GI blur back into giA
            commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), giFramebufferA.getHandle(), giW, giH,
                clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
            drawFullscreen(stack, commandBuffer, shaderProgram.getGiBlurPipeline(), renderData.getGiBlurBSet(frameIndex),
                0.0f, 1.0f / giH, 0.0f, 0.0f);
            commandBuffer.endRenderPassCmd();
            barrier(commandBuffer.getCommandBuffer(), stack,
                VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);
        }

        // 5. full-resolution GI/AO application; with GI disabled this is a pass-through copy
        VulkanFramebuffer sceneGiFramebuffer = sceneGI.getFramebuffer(frameIndex);
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), sceneGiFramebuffer.getHandle(),
            sceneGiFramebuffer.getWidth(), sceneGiFramebuffer.getHeight(), clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
        drawFullscreen(stack, commandBuffer, shaderProgram.getGiApplyPipeline(), renderData.getGiApplySet(frameIndex),
            DIRECT_AO_SHARE, DIRECT_GI_SHARE, giActive ? 1.0f : 0.0f, GI_DEBUG);
        commandBuffer.endRenderPassCmd();
        barrier(commandBuffer.getCommandBuffer(), stack,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);
        recordExposureMeter(commandBuffer, stack, frameIndex);

        VulkanFramebuffer bloomFramebufferA = bloomA.getFramebuffer(frameIndex);
        VulkanFramebuffer bloomFramebufferB = bloomB.getFramebuffer(frameIndex);
        int bloomW = bloomFramebufferA.getWidth();
        int bloomH = bloomFramebufferA.getHeight();

        // 6. bright pass + 2x downsample into bloomA
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), bloomFramebufferA.getHandle(), bloomW, bloomH,
            clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
        drawFullscreen(stack, commandBuffer, shaderProgram.getBrightPipeline(), renderData.getBrightSet(frameIndex),
            BLOOM_THRESHOLD, 0.0f, 0.0f, 0.0f);
        commandBuffer.endRenderPassCmd();
        barrier(commandBuffer.getCommandBuffer(), stack,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);

        // 7. horizontal blur bloomA -> bloomB
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), bloomFramebufferB.getHandle(), bloomW, bloomH,
            clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
        drawFullscreen(stack, commandBuffer, shaderProgram.getBlurPipeline(), renderData.getBlurASet(frameIndex),
            BLOOM_RADIUS / bloomW, 0.0f, 0.0f, 0.0f);
        commandBuffer.endRenderPassCmd();
        barrier(commandBuffer.getCommandBuffer(), stack,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_SHADER_READ_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_SHADER_READ_BIT);

        // 8. vertical blur bloomB -> bloomA (final bloom texture)
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), bloomFramebufferA.getHandle(), bloomW, bloomH,
            clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
        drawFullscreen(stack, commandBuffer, shaderProgram.getBlurPipeline(), renderData.getBlurBSet(frameIndex),
            0.0f, BLOOM_RADIUS / bloomH, 0.0f, 0.0f);
        commandBuffer.endRenderPassCmd();
        barrier(commandBuffer.getCommandBuffer(), stack,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);

        VulkanFramebuffer bloomFramebufferC = bloomC.getFramebuffer(frameIndex);
        VulkanFramebuffer bloomFramebufferD = bloomD.getFramebuffer(frameIndex);
        int bloomW2 = bloomFramebufferC.getWidth();
        int bloomH2 = bloomFramebufferC.getHeight();

        // 9. downsample half-res bloom into quarter-res bloomC
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), bloomFramebufferC.getHandle(), bloomW2, bloomH2,
            clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
        drawFullscreen(stack, commandBuffer, shaderProgram.getDownsamplePipeline(), renderData.getDownsampleSet(frameIndex),
            0.0f, 0.0f, 0.0f, 0.0f);
        commandBuffer.endRenderPassCmd();
        barrier(commandBuffer.getCommandBuffer(), stack,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);

        // 10. horizontal blur bloomC -> bloomD
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), bloomFramebufferD.getHandle(), bloomW2, bloomH2,
            clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
        drawFullscreen(stack, commandBuffer, shaderProgram.getBlurPipeline(), renderData.getBlurCSet(frameIndex),
            BLOOM_RADIUS / bloomW2, 0.0f, 0.0f, 0.0f);
        commandBuffer.endRenderPassCmd();
        barrier(commandBuffer.getCommandBuffer(), stack,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_SHADER_READ_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK11.VK_ACCESS_SHADER_READ_BIT);

        // 11. vertical blur bloomD -> bloomC (wide bloom texture)
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), bloomFramebufferC.getHandle(), bloomW2, bloomH2,
            clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
        drawFullscreen(stack, commandBuffer, shaderProgram.getBlurPipeline(), renderData.getBlurDSet(frameIndex),
            0.0f, BLOOM_RADIUS / bloomH2, 0.0f, 0.0f);
        commandBuffer.endRenderPassCmd();
        barrier(commandBuffer.getCommandBuffer(), stack,
            VK11.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK11.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
            VK11.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, VK11.VK_ACCESS_SHADER_READ_BIT);

        // 12. full-resolution composite: scene + narrow/wide bloom, exposure, ACES and simple grading
        VulkanFramebuffer output = (antiAliasing != null ? antiAliasingInput : framebufferObject).getFramebuffer(frameIndex);
        commandBuffer.beginRenderPassCmd(stack, renderPass.getHandle(), output.getHandle(), output.getWidth(), output.getHeight(),
            clearValues, VK11.VK_SUBPASS_CONTENTS_INLINE);
        drawFullscreen(stack, commandBuffer, shaderProgram.getCompositePipeline(), renderData.getCompositeSet(frameIndex),
            renderData.getExposure(), BLOOM_STRENGTH, SATURATION, POST_ENABLED ? 1.0f : 0.0f);
        commandBuffer.endRenderPassCmd();
        if (antiAliasing != null) antiAliasing.record(commandBuffer, stack, frameIndex);
        recordFramebufferCapture(commandBuffer, stack, frameIndex);

        if (profiler != null) {
            profiler.cmdWriteTimestamp(commandBuffer.getCommandBuffer(), frameIndex, 3, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
        }
        VkDebug.endLabel(commandBuffer.getCommandBuffer());
        commandBuffer.endRecording();
    }

    private void recordExposureMeter(PrimaryCommandBuffer commandBuffer, MemoryStack stack, int frameIndex) {
        if(!METERED_EXPOSURE || exposureReadbackBuffers[frameIndex] == null) return;
        if((exposureRecordSequence++ % EXPOSURE_METER_INTERVAL) != 0) return;
        VulkanImage image = sceneGI.getImage(frameIndex);
        int sourceWidth = sceneGI.getFramebuffer(frameIndex).getWidth();
        int sourceHeight = sceneGI.getFramebuffer(frameIndex).getHeight();
        int width = Math.min(EXPOSURE_METER_WIDTH, sourceWidth);
        int height = Math.min(EXPOSURE_METER_HEIGHT, sourceHeight);
        if(width < 8 || height < 8) return;
        int x = Math.max(0, (sourceWidth - width) / 2);
        int y = Math.max(0, (sourceHeight - height) / 2);

        CommandBufferUtils.recordTransitionImageLayout(commandBuffer, stack, image, VK11.VK_FORMAT_R16G16B16A16_SFLOAT,
            VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, 1);
        VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack)
            .bufferOffset(0)
            .bufferRowLength(0)
            .bufferImageHeight(0)
            .imageOffset(offset -> offset.set(x, y, 0))
            .imageExtent(extent -> extent.set(width, height, 1));
        region.imageSubresource().aspectMask(VK11.VK_IMAGE_ASPECT_COLOR_BIT);
        region.imageSubresource().mipLevel(0);
        region.imageSubresource().baseArrayLayer(0);
        region.imageSubresource().layerCount(1);
        VK11.vkCmdCopyImageToBuffer(commandBuffer.getCommandBuffer(), image.getHandle(),
            VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, exposureReadbackBuffers[frameIndex].getHandle(), region);
        CommandBufferUtils.recordTransitionImageLayout(commandBuffer, stack, image, VK11.VK_FORMAT_R16G16B16A16_SFLOAT,
            VK11.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 1);
        exposureMeterPending[frameIndex] = true;
        exposureMeterWidths[frameIndex] = width;
        exposureMeterHeights[frameIndex] = height;
    }

    /** Reads the completed centre crop for this frame slot and adapts the environment exposure from measured scene luminance. */
    public void updateExposureMeter(int frameIndex, ca.artemis.engine.render.world.Environment environment) {
        if(!exposureMeterPending[frameIndex] || exposureMeter == null) return;
        exposureMeterPending[frameIndex] = false;
        VulkanBuffer readback = exposureReadbackBuffers[frameIndex];
        int width = exposureMeterWidths[frameIndex];
        int height = exposureMeterHeights[frameIndex];
        long bytes = (long)width * height * 8;
        readback.invalidate(0, bytes);
        ByteBuffer mapped = readback.map();
        try {
            lastMeasuredMeanLog = ExposureMeter.analyseR16G16B16A16(mapped, width, height);
        } finally {
            readback.unmap();
        }
        if(!Float.isFinite(exposureMeter.getCurrentExposure())) exposureMeter.reset(environment.exposureBaseline);
        float referenceMeanLog = EXPOSURE_REFERENCE_DAY_LOG
            + (EXPOSURE_REFERENCE_NIGHT_LOG - EXPOSURE_REFERENCE_DAY_LOG) * environment.exposureNightWeight;
        long now = System.nanoTime();
        float deltaSeconds = exposureLastUpdateNanos == 0
            ? 1f / 30f
            : Math.min(0.5f, (now - exposureLastUpdateNanos) / 1_000_000_000f);
        exposureLastUpdateNanos = now;
        environment.exposure = exposureMeter.update(lastMeasuredMeanLog, environment.exposureBaseline, referenceMeanLog, deltaSeconds);
        if(EXPOSURE_DEBUG && ++exposureMeterUpdates % 30 == 0) {
            System.out.printf("[exposure] meanLog %.3f exposure %.3f%n", lastMeasuredMeanLog, environment.exposure);
        }
    }

    /** Returns the currently active runtime renderer parameters in stable order. */
    public Map<String, Float> getRuntimeParameters() {
        if(exposureMeter == null) return Map.of();
        ExposureMeter.Tuning tuning = exposureMeter.getTuning();
        Map<String, Float> parameters = new LinkedHashMap<>();
        parameters.put(PARAMETER_EXPOSURE_BRIGHTEN_STOPS, tuning.brightenStops());
        parameters.put(PARAMETER_EXPOSURE_DARKEN_STOPS, tuning.darkenStops());
        parameters.put(PARAMETER_EXPOSURE_BRIGHTEN_SECONDS, tuning.brightenSeconds());
        parameters.put(PARAMETER_EXPOSURE_DARKEN_SECONDS, tuning.darkenSeconds());
        return Collections.unmodifiableMap(parameters);
    }

    /** Applies validated exposure parameters atomically. Unknown keys reject the whole update. */
    public void setRuntimeParameters(Map<String, Float> parameters) {
        if(parameters == null || parameters.isEmpty()) {
            throw new IllegalArgumentException("At least one renderer parameter is required");
        }
        if(exposureMeter == null) {
            throw new IllegalArgumentException("Metered exposure is disabled; exposure parameters are not active");
        }
        ExposureMeter.Tuning current = exposureMeter.getTuning();
        float brightenStops = current.brightenStops();
        float darkenStops = current.darkenStops();
        float brightenSeconds = current.brightenSeconds();
        float darkenSeconds = current.darkenSeconds();
        for(Map.Entry<String, Float> entry : parameters.entrySet()) {
            Float boxedValue = entry.getValue();
            if(boxedValue == null || !Float.isFinite(boxedValue)) {
                throw new IllegalArgumentException(entry.getKey() + " must be a finite number");
            }
            float value = boxedValue;
            switch(entry.getKey()) {
                case PARAMETER_EXPOSURE_BRIGHTEN_STOPS -> brightenStops = value;
                case PARAMETER_EXPOSURE_DARKEN_STOPS -> darkenStops = value;
                case PARAMETER_EXPOSURE_BRIGHTEN_SECONDS -> brightenSeconds = value;
                case PARAMETER_EXPOSURE_DARKEN_SECONDS -> darkenSeconds = value;
                default -> throw new IllegalArgumentException("Unsupported renderer parameter: " + entry.getKey());
            }
        }
        exposureMeter.setTuning(new ExposureMeter.Tuning(current.minExposure(), current.maxExposure(),
            brightenStops, darkenStops, brightenSeconds, darkenSeconds));
    }

    public float getLastMeasuredMeanLog() {
        return lastMeasuredMeanLog;
    }

    private void drawFullscreen(MemoryStack stack, PrimaryCommandBuffer commandBuffer, GraphicsPipeline pipeline,
            DescriptorSet descriptorSet, float p0, float p1, float p2, float p3) {
        commandBuffer.bindPipelineCmd(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        commandBuffer.bindVertexBufferCmd(stack, renderData.getQuad().getVertexBuffer());
        commandBuffer.bindIndexBufferCmd(renderData.getQuad().getIndexBuffer());
        commandBuffer.bindDescriptorSetsCmd(stack, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.getPipelineLayout(), descriptorSet);
        FloatBuffer pushConstants = stack.callocFloat(4);
        pushConstants.put(0, p0).put(1, p1).put(2, p2).put(3, p3);
        VK11.vkCmdPushConstants(commandBuffer.getCommandBuffer(), pipeline.getPipelineLayout(),
            VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, pushConstants);
        commandBuffer.drawIndexedCmd(Math.toIntExact(renderData.getQuad().getIndexBuffer().getLength()), 1);
    }

    static void barrier(VkCommandBuffer commandBuffer, MemoryStack stack, int srcStage, int dstStage, int srcAccess, int dstAccess) {
        VkMemoryBarrier.Buffer memoryBarrier = VkMemoryBarrier.calloc(1, stack)
            .sType(VK11.VK_STRUCTURE_TYPE_MEMORY_BARRIER)
            .srcAccessMask(srcAccess)
            .dstAccessMask(dstAccess);
        VK11.vkCmdPipelineBarrier(commandBuffer, srcStage, dstStage, 0, memoryBarrier, null, null);
    }

    private void submitPrimaryCommandBuffer(MemoryStack stack, VulkanContext context, LongBuffer pWaitSemaphores,
            IntBuffer pWaitDstStageMask, LongBuffer pSignalSemaphores, VulkanFence inFlightFence, int frameIndex) {
        VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack);
        submitInfo.sType(VK11.VK_STRUCTURE_TYPE_SUBMIT_INFO);
        submitInfo.waitSemaphoreCount(1);
        submitInfo.pWaitSemaphores(pWaitSemaphores);
        submitInfo.pWaitDstStageMask(pWaitDstStageMask);

        PointerBuffer pCommandBuffers = stack.callocPointer(1);
        pCommandBuffers.put(0, commandBuffers.get(frameIndex).getCommandBuffer());
        submitInfo.pCommandBuffers(pCommandBuffers);
        submitInfo.pSignalSemaphores(pSignalSemaphores);

        if (VK11.vkQueueSubmit(context.getDevice().getGraphicsQueue(), submitInfo, inFlightFence.getHandle()) != VK11.VK_SUCCESS) {
            throw new RuntimeException("Failed to submit post command buffer!");
        }
    }
}
