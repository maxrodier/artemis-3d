package ca.artemis.engine.render.entity;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.render.RenderConfig;
import ca.artemis.engine.render.RenderData;
import ca.artemis.vulkan.api.commands.CommandPool;
import ca.artemis.vulkan.api.commands.SecondaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanContext;
import ca.artemis.engine.render.debug.GpuProfiler;
import ca.artemis.vulkan.api.descriptor.DescriptorType;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.framebuffer.SurfaceSupportDetails;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.memory.VulkanImageView;
import ca.artemis.engine.core.Keyboard;
import ca.artemis.engine.core.Mouse;
import ca.artemis.engine.render.ArtemisRenderingEngine;
import ca.artemis.engine.render.world.Environment;
import ca.artemis.engine.render.world.FlyCamera;
import ca.artemis.engine.maths.Matrix4f;
import ca.artemis.engine.render.scene.RecordStats;
import ca.artemis.engine.render.scene.RenderTexture;
import ca.artemis.engine.render.scene.RenderWeather;
import ca.artemis.engine.render.scene.RenderWorld;
import ca.artemis.engine.render.scene.ZoneUniformLayout;

/**
 * Drives the entity renderer for a static {@link RenderWorld}: owns camera,
 * environment and per-frame uniforms, then records the geometry, lighting and
 * forward subpass command buffers.
 */
public class EntityRenderData extends RenderData {

    // CameraUBO layout (must match world.vert/world.frag):
    // mat4 view, mat4 proj, vec4 sunDir, vec4 sunColor, vec4 camPos, vec4 fogColor, vec4 fogParams
    // then the fixed weather-zone array shared with the entity shaders
    private static final int SHADOW_OFFSET = 52 + ZoneUniformLayout.ZONE_DATA_FLOATS;
    private static final int SHADOW_FLOATS = 64; // 3 x mat4, splits vec4, texel vec4, normalized constant/slope bias vec4s
    private static final int ENV_OFFSET = SHADOW_OFFSET + SHADOW_FLOATS; // 2 vec4: sky ambient, ground ambient
    private static final int UBO_FLOATS = ENV_OFFSET + 40; // env[0..6] existing state, env[7] sun dir/daylight, env[8] moon dir, env[9] sun radius / sky exposure / sky-fog flag
    private static final int UBO_BYTES = UBO_FLOATS * 4;

    // sun direction pointing TOWARD the sun (Z-up world), warm late-afternoon like the Blender scene

    private final Environment environment = new Environment();
    private static final String SKY_PROP = System.getProperty("artemis.sky", "atmosphere");
    private static final int SKY_MODE = "panorama".equals(SKY_PROP) ? 1 : "off".equals(SKY_PROP) ? 0 : "procedural".equals(SKY_PROP) ? 2 : 3;
    private static final float GROUND_ALBEDO = Float.parseFloat(System.getProperty("artemis.groundAlbedo", "0.3"));
    private static final float MIE_SCALE = Float.parseFloat(System.getProperty("artemis.atmoMie", "1.0"));
    private static final float SUN_RADIUS = Float.parseFloat(System.getProperty("artemis.sunRadius", "0.00465"));
    private static final float SKY_EXPOSURE = Float.parseFloat(System.getProperty("artemis.skyExposure", String.valueOf(3.8f / (float) Math.PI)));
    private static final boolean SKY_FOG_DIR = !"avg".equals(System.getProperty("artemis.skyFog", "dir"));
    // Adanos exponential height fog (atmosphere sky only; -Dartemis.fog=linear keeps the legacy linear fog).
    // Density 0.00027/m is the sunny baseline captured from Adanos (environment-frames.tsv); scale height and
    // reference height are not recoverable from the shaders (CPU-side constants) and are tunable guesses.
    private static final boolean ADANOS_FOG = SKY_MODE == 3 && !"linear".equals(System.getProperty("artemis.fog", "adanos"));
    private static final float FOG_BASE_DENSITY = Float.parseFloat(System.getProperty("artemis.fogBaseDensity", "0.00027"));
    private static final float FOG_HEIGHT = Float.parseFloat(System.getProperty("artemis.fogHeight", "1000"));
    private static final float FOG_REFERENCE = Float.parseFloat(System.getProperty("artemis.fogReference", "0"));
    private static final float FOG_START = Float.parseFloat(System.getProperty("artemis.fogStart", "0"));
    private static final float FOG_OVERCAST_GAIN = Float.parseFloat(System.getProperty("artemis.fogOvercastGain", "6"));
    /** Scales the sky-state ambient in atmosphere mode (env[8].w); fitted against Adanos shadow depth. */
    private static final float AMBIENT_SCALE = Float.parseFloat(System.getProperty("artemis.ambientScale", "1.0"));
    private AtmosphereLuts atmosphere;

    private float fogDensity() {
        if (environment.fogDensity > 0f) return environment.fogDensity;
        return ADANOS_FOG ? FOG_BASE_DENSITY * (1f + FOG_OVERCAST_GAIN * Math.max(weather.getOvercast(), 0f)) : 0f;
    }
    private final float[] atmoUbo = new float[AtmosphereLuts.UBO_FLOATS];
    private final RenderWeather weather;
    private final RenderWorld world;
    private final float[] zoneData;
    private final FlyCamera camera;
    private final long startNanos = System.nanoTime();

    private final List<VulkanBuffer> uniformBuffers = new ArrayList<>(); // one per frame in flight
    private final List<DescriptorSet[]> descriptorSets = new ArrayList<>(); // per frame -> one bindless world-material set
    private final List<SecondaryCommandBuffer> secondaryCommandBuffers = new ArrayList<>(); // one per frame in flight
    // lighting resolve + forward subpass buffers and the lighting descriptor sets
    private final List<SecondaryCommandBuffer> lightCommandBuffers = new ArrayList<>();
    private final List<SecondaryCommandBuffer> forwardCommandBuffers = new ArrayList<>();
    private final List<DescriptorSet> lightSets = new ArrayList<>();
    private static final int GEOMETRY_WORKERS = Math.max(1, Integer.getInteger("artemis.geometryWorkers", Math.min(4, Runtime.getRuntime().availableProcessors())));
    private final boolean parallelGeometry = GEOMETRY_WORKERS > 1;
    private final List<List<SecondaryCommandBuffer>> geometryChunkCommandBuffers = new ArrayList<>();
    private final List<ExecutorService> geometryWorkerExecutors = new ArrayList<>();

    // sun shadow cascades
    private long cpuClassify, cpuCascade, cpuRecord, cpuWait;
    private long cpuRecordOpaque, cpuRecordLight, cpuRecordForward;
    private long cpuGeometryWorkerMax, cpuGeometryWorkerSum;
    private final RecordStats opaqueStats = new RecordStats();
    private final RecordStats forwardStats = new RecordStats();
    private int cpuFrames;
    private int selectedLightCount;
    private ShadowMap shadowMap;
    private SkyBox skyBox;
    private LocalLights localLights;
    private final float[][] cascadeVP = new float[ShadowMap.CASCADES][];
    private final float[] cascadeTexel = new float[ShadowMap.CASCADES];
    private final float[] cascadeDepthBias = new float[ShadowMap.CASCADES];
    private final float[] cascadeSlopeBias = new float[ShadowMap.CASCADES];
    private final boolean[] cascadeValid = new boolean[ShadowMap.CASCADES];
    private final boolean[] cascadeRender = new boolean[ShadowMap.CASCADES];
    private final int[] cascadeAge = new int[ShadowMap.CASCADES];
    private final float[] cascadeCenterX = new float[ShadowMap.CASCADES];
    private final float[] cascadeCenterY = new float[ShadowMap.CASCADES];
    private final float[] cascadeRadius = new float[ShadowMap.CASCADES];
    private final float[] cascadeLightX = new float[ShadowMap.CASCADES];
    private final float[] cascadeLightY = new float[ShadowMap.CASCADES];
    private final float[] cascadeLightZ = new float[ShadowMap.CASCADES];
    private static final float[] CASCADE_FAR = parseSplits();
    private static final int[] SHADOW_UPDATE_INTERVAL = parseUpdateIntervals();
    private static final float SHADOW_RADIUS_SCALE = Float.parseFloat(System.getProperty("artemis.shadowRadiusScale", "1.05"));
    private static final float SHADOW_RECENTER_TEXELS = Float.parseFloat(System.getProperty("artemis.shadowRecenterTexels", "12"));
    private static final float SHADOW_CASTER_PULLBACK = Float.parseFloat(System.getProperty("artemis.shadowCasterPullback", "2500"));
    private static final float SHADOW_BIAS_BASE = Float.parseFloat(System.getProperty("artemis.shadowBiasBase", "0.005"));
    private static final float SHADOW_BIAS_TEXELS = Float.parseFloat(System.getProperty("artemis.shadowBiasTexels", "0.05"));
    private static final float SHADOW_BIAS_SLOPE_TEXELS = Float.parseFloat(System.getProperty("artemis.shadowBiasSlopeTexels", "0.35"));

    private static float[] parseSplits() {
        String[] t = System.getProperty("artemis.shadowSplits", "40,160,600").split(",");
        return new float[]{Float.parseFloat(t[0]), Float.parseFloat(t[1]), Float.parseFloat(t[2])};
    }

    private static int[] parseUpdateIntervals() {
        String[] t = System.getProperty("artemis.shadowUpdate", "1,2,3").split(",");
        return new int[]{Integer.parseInt(t[0]), Integer.parseInt(t[1]), Integer.parseInt(t[2])};
    }

    private final VulkanContext context;
    private final EntityRenderer entityRenderer;
    private final Keyboard keyboard;
    private final Mouse mouse;

    // hero-follow camera: when followTarget is set, the mouse orbits and the camera
    // repositiones behind the target each frame; WASD is left to the character controller.
    // V toggles back to free-fly. Scripted-capture teleports (freezeFrames) win over follow.
    public java.util.function.DoubleSupplier followX, followY, followZ;
    public boolean followMode = false;
    public float followDistance = 4.5f;
    public float followHeight = 2.0f;

    public void setTimeOfDay(float hour) {
        environment.setHour(hour);
    }

    public EntityRenderData(RenderWorld world, RenderWeather weather, float[] zoneData,
            VulkanContext context, EntityRenderer entityRenderer, Keyboard keyboard, Mouse mouse, long windowId) {
        if (zoneData.length != ZoneUniformLayout.ZONE_DATA_FLOATS) {
            throw new IllegalArgumentException("zone data must contain " + ZoneUniformLayout.ZONE_DATA_FLOATS + " floats, got " + zoneData.length);
        }
        this.world = world;
        this.weather = weather;
        this.zoneData = zoneData.clone();
        this.context = context;
        this.entityRenderer = entityRenderer;
        this.keyboard = keyboard;
        this.mouse = mouse;

        camera = createSpawnCamera(world, windowId);
        for (int c = 0; c < ShadowMap.CASCADES; c++) cascadeVP[c] = Matrix4f.identity();

        createUniformBuffers(context);
        atmosphere = new AtmosphereLuts(context); // always: every material set binds its state buffer / sky-view (shaders use them statically)
        atmosphere.updateUniforms(0, atmosphereUbo());
        atmosphere.buildStaticLuts();
        shadowMap = new ShadowMap(context.getDevice(), context.getMemoryAllocator(), entityRenderer.getShaderProgram().getDescriptorSetLayouts()[0]);
        localLights = new LocalLights(context.getMemoryAllocator(), ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT, world.getLocalLightData());
        createDescriptorSets(context);
        allocateSecondaryCommandBuffers();
        entityRenderer.setPreMainPass(this::recordPreMain);
        skyBox = new SkyBox(context.getDevice(), world);
        if (skyBox.available) environment.setSky(skyBox.lightAzimuth, skyBox.horizon, skyBox.exposure);
        createLightDescriptorSets(context);
    }

    public FlyCamera getCamera() {
        return camera;
    }

    public VulkanBuffer getUniformBuffer(int frame) {
        return uniformBuffers.get(frame);
    }

    public AtmosphereLuts getAtmosphere() {
        return atmosphere;
    }

    public LocalLights getLocalLights() {
        return localLights;
    }

    public Environment getEnvironment() {
        return environment;
    }

    public RenderWorld getWorld() {
        return world;
    }

    private static FlyCamera createSpawnCamera(RenderWorld world, long windowId) {
        String override = System.getProperty("campos");
        if (override != null) {
            String[] t = override.split(",");
            return new FlyCamera(Float.parseFloat(t[0]), Float.parseFloat(t[1]), Float.parseFloat(t[2]),
                (float) Math.toRadians(Double.parseDouble(t[3])), (float) Math.toRadians(Double.parseDouble(t[4])), windowId);
        }
        float cx = world.getCenterX(), cy = world.getCenterY(), cz = world.getCenterZ();
        float spawnFrameExtent = Math.min(world.getWorldSize(), 300f);
        // similar framing to the Blender preview camera
        float px = cx, py = cy - spawnFrameExtent * 0.55f, pz = cz + spawnFrameExtent * 0.30f;
        float dx = cx - px, dy = cy - py, dz = cz - pz;
        float len = (float) Math.sqrt(dx*dx + dy*dy + dz*dz);
        float yaw = (float) Math.atan2(dx, dy);
        float pitch = (float) Math.asin(dz / len);
        return new FlyCamera(px, py, pz, yaw, pitch, windowId);
    }

    private static float[] norm3(float x, float y, float z) {
        float l = (float) Math.sqrt(x*x + y*y + z*z);
        return new float[]{x/l, y/l, z/l, 0f};
    }

    private void createUniformBuffers(VulkanContext context) {
        for (int i = 0; i < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; i++) {
            uniformBuffers.add(new VulkanBuffer.Builder()
                .setLength(1)
                .setSize(UBO_BYTES)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                .setMemoryIntent(MemoryIntent.HOST_VISIBLE)
                .build(context.getMemoryAllocator()));
        }
    }

    private void createDescriptorSets(VulkanContext context) {
        EntityShaderProgram program = entityRenderer.getShaderProgram();
        int materialCount = world.getMaterialCount();
        if (materialCount <= 0) throw new IllegalStateException("World exposes no materials for the bindless texture table");
        if (materialCount > EntityShaderProgram.MATERIAL_TEXTURE_CAPACITY) {
            throw new IllegalStateException("World material count " + materialCount
                + " exceeds bindless capacity " + EntityShaderProgram.MATERIAL_TEXTURE_CAPACITY);
        }
        RenderTexture fallback = world.getMaterial(0);
        for (int f = 0; f < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; f++) {
            DescriptorSet set = new DescriptorSet(context.getDevice(), program.getDescriptorPool(), program.getDescriptorSetLayouts()[0]);
            set.updateDescriptorBuffer(uniformBuffers.get(f), UBO_BYTES, 0, 0, DescriptorType.UNIFORM_BUFFER);

            // Four fixed-size bindless tables, indexed by material index in the shaders.
            // Unused elements are deliberately initialized to the fallback texture: the
            // layout does not use partially-bound descriptor indexing, so every element
            // must always contain a valid image view. Streaming eviction can replace a
            // slot with the same fallback after all frames that may reference it retire.
            for (int binding = 1; binding <= 4; binding++) {
                DescriptorSet.ImageDescriptor fallbackDescriptor = DescriptorSet.ImageDescriptor.combinedImageSampler(
                    switch (binding) {
                        case 1 -> fallback.getView();
                        case 2 -> fallback.getView2();
                        case 3 -> fallback.getView3();
                        default -> fallback.getView4();
                    }, world.getSampler(), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                List<DescriptorSet.ImageDescriptor> descriptors = new ArrayList<>(EntityShaderProgram.MATERIAL_TEXTURE_CAPACITY);
                for (int i = 0; i < EntityShaderProgram.MATERIAL_TEXTURE_CAPACITY; i++) descriptors.add(fallbackDescriptor);
                for (int m = 0; m < materialCount; m++) {
                    RenderTexture mat = world.getMaterial(m);
                    descriptors.set(m, DescriptorSet.ImageDescriptor.combinedImageSampler(
                        switch (binding) {
                            case 1 -> mat.getView();
                            case 2 -> mat.getView2();
                            case 3 -> mat.getView3();
                            default -> mat.getView4();
                        }, world.getSampler(), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
                }
                // MemoryStack-backed descriptor updates use a shared thread-local frame;
                // update large bindless tables in small contiguous chunks.
                int chunkSize = 256;
                for (int first = 0; first < descriptors.size(); first += chunkSize) {
                    int end = Math.min(descriptors.size(), first + chunkSize);
                    set.updateWrites(List.of(new DescriptorSet.ImageWrite(
                        binding, first, DescriptorType.COMBINED_IMAGE_SAMPLER, descriptors.subList(first, end))));
                }
            }

            set.updateDescriptorBuffer(atmosphere.getStateBuffer(f), AtmosphereLuts.STATE_BYTES, 0, 5, DescriptorType.UNIFORM_BUFFER);
            set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(atmosphere.getSkyViewView(f), atmosphere.getSkyViewSampler(), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 6, DescriptorType.COMBINED_IMAGE_SAMPLER);
            for (int c = 0; c < ShadowMap.CASCADES; c++) {
                VulkanImageView shadowView = shadowMap.getDepthView(c);
                int shadowLayout = VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL;
                set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(shadowView, world.getSampler(), shadowLayout), 7 + c, DescriptorType.COMBINED_IMAGE_SAMPLER);
            }
            set.updateDescriptorBuffer(localLights.getBuffer(f), localLights.getBytes(), 0, 10, DescriptorType.STORAGE_BUFFER);
            RenderTexture backdropCoverage = world.getBackdropCoverageTexture();
            if (backdropCoverage == null) backdropCoverage = fallback;
            set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(
                backdropCoverage.getView(), world.getSampler(), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL),
                11, DescriptorType.COMBINED_IMAGE_SAMPLER);
            descriptorSets.add(new DescriptorSet[] {set});
        }
    }

    private ca.artemis.vulkan.api.framebuffer.FramebufferObject boundTargets;
    private int updateCount;

    /**
     * The entity framebuffer is recreated on window resize; the lighting descriptor sets reference its G-buffer
     * and depth views as input attachments, so rebind them whenever the framebuffer object changed.
     * (Resize runs after vkDeviceWaitIdle, so the sets are not in use.)
     */
    private void refreshLightTargets(VulkanContext context) {
        EntityRenderer er = entityRenderer;
        var fbo = er.getFramebufferObject();
        if (fbo == boundTargets) return;
        for (int f = 0; f < lightSets.size(); f++) {
            DescriptorSet set = lightSets.get(f);
            for (int k = 0; k < 3; k++) {
                set.updateDescriptorImage(DescriptorSet.ImageDescriptor.image(fbo.getExtraImageView(k, f), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 1 + k, DescriptorType.INPUT_ATTACHMENT);
            }
            set.updateDescriptorImage(DescriptorSet.ImageDescriptor.image(fbo.getDepthImageView(f), VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL), 4, DescriptorType.INPUT_ATTACHMENT);
        }
        boundTargets = fbo;
    }

    private void createLightDescriptorSets(VulkanContext context) {
        EntityRenderer er = entityRenderer;
        EntityShaderProgram program = er.getShaderProgram();
        for (int f = 0; f < ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT; f++) {
            DescriptorSet set = new DescriptorSet(context.getDevice(), program.getLightPool(), program.getLightLayout());
            set.updateDescriptorBuffer(uniformBuffers.get(f), UBO_BYTES, 0, 0, DescriptorType.UNIFORM_BUFFER);
            for (int k = 0; k < 3; k++) {
                set.updateDescriptorImage(DescriptorSet.ImageDescriptor.image(er.getFramebufferObject().getExtraImageView(k, f), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 1 + k, DescriptorType.INPUT_ATTACHMENT);
            }
            set.updateDescriptorImage(DescriptorSet.ImageDescriptor.image(er.getFramebufferObject().getDepthImageView(f), VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL), 4, DescriptorType.INPUT_ATTACHMENT);
            for (int c = 0; c < ShadowMap.CASCADES; c++) {
                set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(shadowMap.getDepthView(c), world.getSampler(), VK11.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL), 5 + c, DescriptorType.COMBINED_IMAGE_SAMPLER);
            }
            for (int k = 0; k < SkyBox.NAMES.length; k++) {
                set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(skyBox.views[k], skyBox.sampler, VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), k < 7 ? 8 + k : 16, DescriptorType.COMBINED_IMAGE_SAMPLER);
            }
            set.updateDescriptorImage(DescriptorSet.ImageDescriptor.combinedImageSampler(atmosphere.getSkyViewView(f), atmosphere.getSkyViewSampler(), VK11.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL), 17, DescriptorType.COMBINED_IMAGE_SAMPLER);
            set.updateDescriptorBuffer(atmosphere.getStateBuffer(f), AtmosphereLuts.STATE_BYTES, 0, 18, DescriptorType.UNIFORM_BUFFER);
            set.updateDescriptorBuffer(localLights.getBuffer(f), localLights.getBytes(), 0, 15, DescriptorType.STORAGE_BUFFER);
            lightSets.add(set);
        }
        boundTargets = entityRenderer.getFramebufferObject();
    }

    private void recordPreMain(MemoryStack stack, org.lwjgl.vulkan.VkCommandBuffer cb, int frame) {
        if (SKY_MODE == 3) atmosphere.record(stack, cb, frame);
        recordShadowPass(stack, cb, frame);
    }

    /** AtmosphereUBO contents for this frame: sun/moon in ATMOSPHERE space (render (x,y,z) -> (x, z, -y)). */
    private float[] atmosphereUbo() {
        float[] s = environment.sunDirTrue, m = environment.moonDir, u = atmoUbo;
        u[0] = s[0]; u[1] = s[2]; u[2] = -s[1]; u[3] = Environment.SUN_ILLUM;
        u[4] = m[0]; u[5] = m[2]; u[6] = -m[1]; u[7] = Environment.MOON_ILLUM * environment.moonWeight();
        u[8] = Environment.MOON_TINT[0]; u[9] = Environment.MOON_TINT[1]; u[10] = Environment.MOON_TINT[2]; u[11] = 0f;
        float altKm = Math.max(0.0005f, Math.min(20f, camera.eye()[2] * 0.001f));
        u[12] = altKm; u[13] = GROUND_ALBEDO; u[14] = 0.15f; u[15] = MIE_SCALE;
        for (int i = 0; i < 3; i++) u[16 + i] = environment.nightFloorUp[i] * Environment.LIGHT_PI;
        u[19] = Environment.SUN_DISK_GAIN;
        return u;
    }

    private void recordShadowPass(MemoryStack stack, org.lwjgl.vulkan.VkCommandBuffer cb, int frame) {
        if (Boolean.getBoolean("artemis.noShadows")) return;
        EntityShaderProgram program = entityRenderer.getShaderProgram();
        for (int c = 0; c < ShadowMap.CASCADES; c++) {
            if (!cascadeRender[c]) continue;
            shadowMap.beginPass(stack, cb, c);
            world.recordShadow(stack, cb, shadowMap.getPipeline(), descriptorSets.get(frame), frame, c, cascadeVP[c]);
            shadowMap.endPass(cb);
        }
    }

    /**
     * Fit one stable orthographic cascade to each camera frustum slice (bounding sphere, texel-snapped),
     * and collect that cascade's casters.
     */
    private void updateCascades(float[] view, float aspect, float[] camPos) {
        float tanHalf = (float) Math.tan(Math.toRadians(Double.parseDouble(System.getProperty("artemis.fov", RenderConfig.DEFAULT_FOV_DEGREES)) * 0.5));
        float[] right = {view[0], view[4], view[8]};
        float[] up = {view[1], view[5], view[9]};
        float[] fwd = {-view[2], -view[6], -view[10]};
        float[] L = environment.lightDir;
        final float K = 5000f; // fixed light distance so cascade centres snap consistently
        float[] base = Matrix4f.lookAt(L[0] * K, L[1] * K, L[2] * K, 0, 0, 0);
        float near = 1f;
        for (int c = 0; c < ShadowMap.CASCADES; c++) {
            float far = CASCADE_FAR[c];
            float[] ctr = new float[3];
            float maxR = 0;
            float[][] corners = new float[8][3];
            int k = 0;
            for (float d : new float[]{near, far}) {
                float hh = d * tanHalf, hw = hh * aspect;
                for (int sy = -1; sy <= 1; sy += 2) for (int sx = -1; sx <= 1; sx += 2) {
                    for (int i = 0; i < 3; i++) corners[k][i] = camPos[i] + fwd[i] * d + right[i] * hw * sx + up[i] * hh * sy;
                    for (int i = 0; i < 3; i++) ctr[i] += corners[k][i] / 8f;
                    k++;
                }
            }
            for (float[] p : corners) {
                float dx = p[0] - ctr[0], dy = p[1] - ctr[1], dz = p[2] - ctr[2];
                maxR = Math.max(maxR, (float) Math.sqrt(dx*dx + dy*dy + dz*dz));
            }
            float radius = (float) Math.ceil(maxR * SHADOW_RADIUS_SCALE * 16f) / 16f;
            float texel = 2f * radius / ShadowMap.SIZE;

            // light-space centre under the fixed base view, snapped to whole texels
            float cx = base[0]*ctr[0] + base[4]*ctr[1] + base[8]*ctr[2]  + base[12];
            float cy = base[1]*ctr[0] + base[5]*ctr[1] + base[9]*ctr[2]  + base[13];
            float cz = base[2]*ctr[0] + base[6]*ctr[1] + base[10]*ctr[2] + base[14];
            float snx = (float) Math.floor(cx / texel + 0.5) * texel;
            float sny = (float) Math.floor(cy / texel + 0.5) * texel;

            int age = ++cascadeAge[c];
            float centerDeltaTexels = cascadeValid[c]
                ? (float) Math.hypot(snx - cascadeCenterX[c], sny - cascadeCenterY[c]) / texel
                : Float.MAX_VALUE;
            boolean sizeChanged = cascadeValid[c] && Math.abs(radius - cascadeRadius[c]) > texel * 0.5f;
            boolean lightChanged = cascadeValid[c] && (Math.abs(L[0] - cascadeLightX[c]) + Math.abs(L[1] - cascadeLightY[c]) + Math.abs(L[2] - cascadeLightZ[c])) > 0.002f;
            boolean updateCascade = !cascadeValid[c] || age >= SHADOW_UPDATE_INTERVAL[c]
                || centerDeltaTexels >= SHADOW_RECENTER_TEXELS || sizeChanged || lightChanged;
            cascadeRender[c] = updateCascade && !Boolean.getBoolean("artemis.noShadows");
            if (!updateCascade) {
                near = far;
                continue;
            }
            cascadeAge[c] = 0;
            cascadeValid[c] = true;
            cascadeCenterX[c] = snx;
            cascadeCenterY[c] = sny;
            cascadeRadius[c] = radius;
            cascadeTexel[c] = texel;
            cascadeLightX[c] = L[0];
            cascadeLightY[c] = L[1];
            cascadeLightZ[c] = L[2];

            float[] lv = base.clone();
            lv[12] -= snx;
            lv[13] -= sny;
            float d0 = -cz;
            float projectionMargin = Math.max(0.1f, texel * 4f);
            float nearD = d0 - radius - projectionMargin;
            float farD = d0 + radius + projectionMargin;
            lv[14] += nearD;
            float depthRange = farD - nearD;
            cascadeDepthBias[c] = (SHADOW_BIAS_BASE + texel * SHADOW_BIAS_TEXELS) / depthRange;
            cascadeSlopeBias[c] = texel * SHADOW_BIAS_SLOPE_TEXELS / depthRange;

            float[] proj = new float[16];
            proj[0] = 1f / radius;
            proj[5] = 1f / radius;
            proj[10] = -1f / depthRange;
            proj[15] = 1f;
            cascadeVP[c] = Matrix4f.mul(proj, lv);

            float minRadius = texel * 3f;
            world.classifyShadow(getFrameIndex(), c, lv, radius, -SHADOW_CASTER_PULLBACK, depthRange,
                minRadius, camPos[0], camPos[1], camPos[2]);
            near = far;
        }
    }

    private void allocateSecondaryCommandBuffers() {
        lightCommandBuffers.addAll(entityRenderer.allocateSecondaryCommandBuffers(context.getDevice(), "G3WorldLight"));
        forwardCommandBuffers.addAll(entityRenderer.allocateSecondaryCommandBuffers(context.getDevice(), "G3WorldForward"));
        if (parallelGeometry) {
            for (int w = 0; w < GEOMETRY_WORKERS; w++) {
                final int worker = w;
                ExecutorService workerExecutor = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "geometry-recorder-" + worker);
                    t.setDaemon(true);
                    return t;
                });
                geometryWorkerExecutors.add(workerExecutor);
                try {
                    // Command pools are thread-confined in the Vulkan API. Allocation therefore happens on the same
                    // single-thread executor that will record, reset, and eventually close this worker's buffers.
                    geometryChunkCommandBuffers.add(workerExecutor.submit(() ->
                        entityRenderer.allocateDedicatedSecondaryCommandBuffers(context.getDevice(), "G3WorldChunk" + worker)).get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new RuntimeException("Interrupted while allocating geometry command buffers", e);
                } catch (java.util.concurrent.ExecutionException e) {
                    throw new RuntimeException("Failed to allocate geometry command buffers", e);
                }
            }
        } else {
            // allocates one secondary command buffer per frame in flight
            secondaryCommandBuffers.addAll(
                entityRenderer.allocateSecondaryCommandBuffers(context.getDevice(), "G3World"));
        }
    }

    private void updateUniformBuffer(MemoryStack stack, VulkanContext context, float[] view, float[] proj) {
        float[] camPos = camera.eye();
        float fogScale = 1f - 0.6f * Math.max(weather.getOvercast(), 0f);
        float fogNear = RenderConfig.fogNear() * fogScale * fogScale;
        float fogFar = (ADANOS_FOG ? RenderConfig.viewEdge() : RenderConfig.fogFar()) * fogScale;

        VulkanBuffer ubo = uniformBuffers.get(getFrameIndex());
        PointerBuffer ppData = stack.callocPointer(1);
        Vma.vmaMapMemory(context.getMemoryAllocator().getHandle(), ubo.getAllocationHandle(), ppData);
        FloatBuffer data = ppData.getFloatBuffer(0, UBO_FLOATS);
        for (int i = 0; i < 16; i++) data.put(i, view[i]);
        for (int i = 0; i < 16; i++) data.put(16 + i, proj[i]);
        data.put(32, environment.lightDir[0]); data.put(33, environment.lightDir[1]); data.put(34, environment.lightDir[2]); data.put(35, 0f);
        data.put(36, environment.lightColor[0]); data.put(37, environment.lightColor[1]); data.put(38, environment.lightColor[2]); data.put(39, 1f);
        data.put(40, camPos[0]); data.put(41, camPos[1]); data.put(42, camPos[2]); data.put(43, shaderTime()); // w = seconds, for light flicker
        data.put(44, environment.fogColor[0]); data.put(45, environment.fogColor[1]); data.put(46, environment.fogColor[2]); data.put(47, 1f);
        SurfaceSupportDetails sd = context.getSurfaceSupportDetails();
        data.put(48, fogNear); data.put(49, fogFar);
        data.put(50, (float) sd.getSurfaceExtent().width()); data.put(51, (float) sd.getSurfaceExtent().height());
        for (int i = 0; i < ZoneUniformLayout.ZONE_DATA_FLOATS; i++) data.put(52 + i, zoneData[i]);
        for (int i = 0; i < 3; i++) { data.put(ENV_OFFSET + i, environment.skyAmbient[i]); data.put(ENV_OFFSET + 4 + i, environment.groundAmbient[i]); }
        data.put(ENV_OFFSET + 3, environment.bakedLightScale); data.put(ENV_OFFSET + 7, 0f);
        // env[2]: sky panorama A, B, blend, enabled   env[3]: azimuth offsets A/B, exposures A/B
        data.put(ENV_OFFSET + 8, environment.skyA); data.put(ENV_OFFSET + 9, environment.skyB);
        data.put(ENV_OFFSET + 10, environment.skyBlend); data.put(ENV_OFFSET + 11, SKY_MODE == 1 && !environment.skyAvailable ? 0f : SKY_MODE);
        data.put(ENV_OFFSET + 12, environment.azOffA); data.put(ENV_OFFSET + 13, environment.azOffB);
        data.put(ENV_OFFSET + 14, environment.expA); data.put(ENV_OFFSET + 15, environment.expB);
        // env[4]: rain, snow, wetness, snow cover   env[5]: overcast, overcast panorama scale, wind xy   env[6]: camera-indoor factor
        data.put(ENV_OFFSET + 16, weather.getRain()); data.put(ENV_OFFSET + 17, weather.getSnow());
        data.put(ENV_OFFSET + 18, weather.getWetness()); data.put(ENV_OFFSET + 19, weather.getSnowCover());
        float ocExposure = skyBox != null && skyBox.available ? skyBox.exposure[7] : 1f;
        data.put(ENV_OFFSET + 20, weather.getOvercast()); data.put(ENV_OFFSET + 21, ocExposure * environment.daylight);
        data.put(ENV_OFFSET + 22, weather.getWindX()); data.put(ENV_OFFSET + 23, weather.getWindY());
        data.put(ENV_OFFSET + 24, weather.getIndoor()); data.put(ENV_OFFSET + 25, fogDensity()); data.put(ENV_OFFSET + 26, FOG_HEIGHT); data.put(ENV_OFFSET + 27, FOG_REFERENCE);
        for (int i = 0; i < 3; i++) { data.put(ENV_OFFSET + 28 + i, SKY_MODE == 3 ? environment.sunDirTrue[i] : environment.sunDir[i]); data.put(ENV_OFFSET + 32 + i, environment.moonDir[i]); }
        data.put(ENV_OFFSET + 31, environment.daylight); data.put(ENV_OFFSET + 35, AMBIENT_SCALE);
        data.put(ENV_OFFSET + 36, SUN_RADIUS); data.put(ENV_OFFSET + 37, SKY_EXPOSURE);
        data.put(ENV_OFFSET + 38, SKY_FOG_DIR ? 1f : 0f); data.put(ENV_OFFSET + 39, FOG_START);
        for (int c = 0; c < ShadowMap.CASCADES; c++) {
            for (int i = 0; i < 16; i++) data.put(SHADOW_OFFSET + c * 16 + i, cascadeVP[c][i]);
        }
        data.put(SHADOW_OFFSET + 48, CASCADE_FAR[0]); data.put(SHADOW_OFFSET + 49, CASCADE_FAR[1]);
        data.put(SHADOW_OFFSET + 50, CASCADE_FAR[2]); data.put(SHADOW_OFFSET + 51, Boolean.getBoolean("artemis.noShadows") ? 0f : 1f);
        data.put(SHADOW_OFFSET + 52, cascadeTexel[0]); data.put(SHADOW_OFFSET + 53, cascadeTexel[1]);
        data.put(SHADOW_OFFSET + 54, cascadeTexel[2]); data.put(SHADOW_OFFSET + 55, 0f);
        for (int c = 0; c < ShadowMap.CASCADES; c++) {
            data.put(SHADOW_OFFSET + 56 + c, cascadeDepthBias[c]);
            data.put(SHADOW_OFFSET + 60 + c, cascadeSlopeBias[c]);
        }
        data.put(SHADOW_OFFSET + 59, 0f); data.put(SHADOW_OFFSET + 63, 0f);
        Vma.vmaUnmapMemory(context.getMemoryAllocator().getHandle(), ubo.getAllocationHandle());
    }

    // reproducible captures: -Dartemis.animTime pins not just skeletal animation but every
    // wall-clock-driven shader time (light flicker, water scroll) to the same constant
    private static final double FROZEN_TIME = Double.parseDouble(System.getProperty("artemis.animTime", "-1"));

    private float shaderTime() {
        return FROZEN_TIME >= 0 ? (float) FROZEN_TIME : (float) ((System.nanoTime() - startNanos) / 1e9);
    }

    private static final int RAIN_PARTICLES = Integer.getInteger("artemis.rainParticles", 12000);
    private static final int SNOW_PARTICLES = Integer.getInteger("artemis.snowParticles", 9000);

    /** rain streaks + snow flakes, procedurally placed in the vertex shader (forward subpass, depth tested) */
    private void recordPrecipitation(MemoryStack stack, SecondaryCommandBuffer cb, EntityShaderProgram program) {
        boolean rain = weather.getRain() > 0.01f, snow = weather.getSnow() > 0.01f;
        if ((!rain && !snow) || weather.getIndoor() > 0.95f) return;
        long layout = program.getParticlePipeline().getPipelineLayout();
        cb.bindPipelineCmd(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, program.getParticlePipeline());
        cb.bindDescriptorSetsCmd(stack, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, layout, descriptorSets.get(getFrameIndex())[0]);
        java.nio.FloatBuffer pc = stack.callocFloat(2);
        if (rain) {
            pc.put(0, 0f).put(1, RAIN_PARTICLES);
            VK11.vkCmdPushConstants(cb.getCommandBuffer(), layout, VK11.VK_SHADER_STAGE_VERTEX_BIT, 0, pc);
            VK11.vkCmdDraw(cb.getCommandBuffer(), 6, RAIN_PARTICLES, 0, 0);
        }
        if (snow) {
            pc.put(0, 1f).put(1, SNOW_PARTICLES);
            VK11.vkCmdPushConstants(cb.getCommandBuffer(), layout, VK11.VK_SHADER_STAGE_VERTEX_BIT, 0, pc);
            VK11.vkCmdDraw(cb.getCommandBuffer(), 6, SNOW_PARTICLES, 0, 0);
        }
    }

    private RecordStats recordGeometryParallel(EntityRenderer entityRenderer, EntityShaderProgram shaderProgram, float time) {
        int frame = getFrameIndex();
        int meshCount = world.getMeshSetCount();
        GpuProfiler profiler = GpuProfiler.instance();
        long[] workerTimes = new long[GEOMETRY_WORKERS];
        List<Future<RecordStats>> futures = new ArrayList<>();
        for (int w = 0; w < GEOMETRY_WORKERS; w++) {
            final int worker = w;
            futures.add(geometryWorkerExecutors.get(worker).submit(() -> {
                long workerStart = System.nanoTime();
                try (MemoryStack workerStack = MemoryStack.stackPush()) {
                    SecondaryCommandBuffer cb = geometryChunkCommandBuffers.get(worker).get(frame);
                    cb.reset();
                    cb.beginRecording(workerStack, VK11.VK_COMMAND_BUFFER_USAGE_RENDER_PASS_CONTINUE_BIT,
                        entityRenderer.getRenderPass(), entityRenderer.getFramebufferObject().getFramebuffer(frame), 0);
                    if (worker == 0 && profiler != null) profiler.cmdWriteTimestamp(cb.getCommandBuffer(), frame, 8, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
                    RecordStats stats = world.record(workerStack, cb, shaderProgram, descriptorSets.get(frame), frame, time, 1, worker, meshCount, GEOMETRY_WORKERS);
                    if (worker == GEOMETRY_WORKERS - 1 && profiler != null) profiler.cmdWriteTimestamp(cb.getCommandBuffer(), frame, 9, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
                    cb.endRecording();
                    workerTimes[worker] = System.nanoTime() - workerStart;
                    return stats;
                }
            }));
        }
        try {
            RecordStats total = new RecordStats();
            for (Future<RecordStats> future : futures) {
                total.add(future.get());
            }
            long max = 0, sum = 0;
            for (long nanos : workerTimes) {
                max = Math.max(max, nanos);
                sum += nanos;
            }
            cpuGeometryWorkerMax += max;
            cpuGeometryWorkerSum += sum;
            return total;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("Interrupted while recording geometry", e);
        } catch (java.util.concurrent.ExecutionException e) {
            throw new RuntimeException("Parallel geometry recording failed", e);
        }
    }

    private void recordSecondaryCommandBuffer(MemoryStack stack, VulkanContext context) {
        EntityShaderProgram shaderProgram = entityRenderer.getShaderProgram();
        float time = shaderTime();
        long t0 = System.nanoTime();
        GpuProfiler profiler = GpuProfiler.instance();
        RecordStats geometry;
        if (parallelGeometry) {
            geometry = recordGeometryParallel(entityRenderer, shaderProgram, time);
        } else {
            SecondaryCommandBuffer cb = secondaryCommandBuffers.get(getFrameIndex());
            cb.reset();
            cb.beginRecording(stack, VK11.VK_COMMAND_BUFFER_USAGE_RENDER_PASS_CONTINUE_BIT,
                entityRenderer.getRenderPass(), entityRenderer.getFramebufferObject().getFramebuffer(getFrameIndex()), 0);
            if (profiler != null) profiler.cmdWriteTimestamp(cb.getCommandBuffer(), getFrameIndex(), 8, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
            geometry = world.record(stack, cb, shaderProgram, descriptorSets.get(getFrameIndex()), getFrameIndex(), time,
                1);
            if (profiler != null) profiler.cmdWriteTimestamp(cb.getCommandBuffer(), getFrameIndex(), 9, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
            cb.endRecording();
        }
        long t1 = System.nanoTime();
        cpuRecordOpaque += t1 - t0;
        opaqueStats.add(geometry);

        SecondaryCommandBuffer lcb = lightCommandBuffers.get(getFrameIndex());
        lcb.reset();
        lcb.beginRecording(stack, VK11.VK_COMMAND_BUFFER_USAGE_RENDER_PASS_CONTINUE_BIT,
            entityRenderer.getRenderPass(), entityRenderer.getFramebufferObject().getFramebuffer(getFrameIndex()), 1);
        if (profiler != null) profiler.cmdWriteTimestamp(lcb.getCommandBuffer(), getFrameIndex(), 10, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
        lcb.bindPipelineCmd(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, shaderProgram.getLightPipeline());
        lcb.bindDescriptorSetsCmd(stack, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS,
            shaderProgram.getLightPipeline().getPipelineLayout(), lightSets.get(getFrameIndex()));
        VK11.vkCmdDraw(lcb.getCommandBuffer(), 3, 1, 0, 0);
        if (profiler != null) profiler.cmdWriteTimestamp(lcb.getCommandBuffer(), getFrameIndex(), 11, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
        lcb.endRecording();
        long t2 = System.nanoTime();

        SecondaryCommandBuffer fcb = forwardCommandBuffers.get(getFrameIndex());
        fcb.reset();
        fcb.beginRecording(stack, VK11.VK_COMMAND_BUFFER_USAGE_RENDER_PASS_CONTINUE_BIT,
            entityRenderer.getRenderPass(), entityRenderer.getFramebufferObject().getFramebuffer(getFrameIndex()), 2);
        if (profiler != null) profiler.cmdWriteTimestamp(fcb.getCommandBuffer(), getFrameIndex(), 12, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
        RecordStats forward = world.record(stack, fcb, shaderProgram, descriptorSets.get(getFrameIndex()), getFrameIndex(), time, 2);
        recordPrecipitation(stack, fcb, shaderProgram);
        if (profiler != null) profiler.cmdWriteTimestamp(fcb.getCommandBuffer(), getFrameIndex(), 13, VK11.VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT);
        fcb.endRecording();
        long t3 = System.nanoTime();
        cpuRecordLight += t2 - t1;
        cpuRecordForward += t3 - t2;
        forwardStats.add(forward);

        if (parallelGeometry) {
            for (int w = 0; w < GEOMETRY_WORKERS; w++) entityRenderer.addToExecutionList("G3WorldChunk" + w, getFrameIndex(), 0);
        } else {
            entityRenderer.addToExecutionList("G3World", getFrameIndex(), 0);
        }
        entityRenderer.addToExecutionList("G3WorldLight", getFrameIndex(), 1);
        entityRenderer.addToExecutionList("G3WorldForward", getFrameIndex(), 2);
    }

    @Override
    public void update(MemoryStack stack) {
        int freezeBefore = camera.freezeFrames;
        camera.update(keyboard, mouse);
        if (followMode && followX != null) {
            if (keyboard.isKeyPressed(org.lwjgl.glfw.GLFW.GLFW_KEY_V)) {
                camera.suppressMovement = !camera.suppressMovement;
            }
            if (camera.suppressMovement && freezeBefore == 0 && camera.freezeFrames == 0) {
                // orbit behind the target: mouse yaw/pitch already applied by camera.update
                double tx = followX.getAsDouble(), ty = followY.getAsDouble(), tz = followZ.getAsDouble();
                float cp = (float) Math.cos(camera.pitch);
                float fx = (float) Math.sin(camera.yaw) * cp;
                float fy = (float) Math.cos(camera.yaw) * cp;
                float fz = (float) Math.sin(camera.pitch);
                camera.posX = (float) tx - fx * followDistance;
                camera.posY = (float) ty - fy * followDistance;
                camera.posZ = (float) tz + followHeight - fz * followDistance;
            }
        }
        refreshLightTargets(context);
        float[] eye = camera.eye();
        weather.update(1f / 60f, eye[0], eye[1], eye[2], keyboard);
        environment.overcast = weather.getOvercast();
        environment.update(1f / 60f, keyboard);
        entityRenderer.setClearColor(environment.fogColor);
        long tWait0 = System.nanoTime();
        entityRenderer.getinFlightFences().get(getFrameIndex()).waitIndefinitely(stack);
        entityRenderer.getinFlightFences().get(getFrameIndex()).reset(stack);
        long tStart = System.nanoTime();
        cpuWait += tStart - tWait0;
        if (SKY_MODE == 3) atmosphere.updateUniforms(getFrameIndex(), atmosphereUbo()); // slot's fence waited; environment already updated

        // per-frame instance classification: frustum cull + LOD split
        SurfaceSupportDetails surface = context.getSurfaceSupportDetails();
        float aspect = surface.getSurfaceExtent().width() / (float) surface.getSurfaceExtent().height();
        float[] view = camera.viewMatrix();
        float fovDeg = Float.parseFloat(System.getProperty("artemis.fov", RenderConfig.DEFAULT_FOV_DEGREES));
        float[] proj = Matrix4f.reversedPerspectiveInfinite((float) Math.toRadians(fovDeg), aspect, 1.0f);
        float[] camPos = camera.eye();
        world.classify(view, (float) Math.tan(Math.toRadians(fovDeg * 0.5)), aspect, 1.0f, RenderConfig.cpuCullDistance(),
            camPos[0], camPos[1], camPos[2], getFrameIndex());

        long t1 = System.nanoTime();
        updateCascades(view, aspect, camPos);
        selectedLightCount = localLights.update(getFrameIndex(), camPos[0], camPos[1], camPos[2]);
        long t2 = System.nanoTime();
        updateUniformBuffer(stack, context, view, proj);
        recordSecondaryCommandBuffer(stack, context);
        long t3 = System.nanoTime();
        cpuCascade += t2 - t1; cpuRecord += t3 - t2; cpuClassify += t1 - tStart;
        if (++cpuFrames % 120 == 0) {
            double frames = cpuFrames;
            System.out.printf("[cpu] fence-wait %.2f ms, classify %.2f ms, cascades+shadow-classify %.2f ms, ubo+record %.2f ms (geometry %.2f light %.2f forward %.2f; geom-workers max %.2f sum %.2f)%n",
                cpuWait / 1e6 / frames, cpuClassify / 1e6 / frames, cpuCascade / 1e6 / frames, cpuRecord / 1e6 / frames,
                cpuRecordOpaque / 1e6 / frames, cpuRecordLight / 1e6 / frames, cpuRecordForward / 1e6 / frames,
                cpuGeometryWorkerMax / 1e6 / frames, cpuGeometryWorkerSum / 1e6 / frames);
            System.out.printf("[draws] geometry draws=%.0f instances=%.0f tris=%.2fM alpha/blend-tris=%.2fM; forward draws=%.0f instances=%.0f tris=%.2fM%n",
                opaqueStats.draws / frames, opaqueStats.instances / frames, opaqueStats.tris / frames / 1e6, opaqueStats.alphaTris / frames / 1e6,
                forwardStats.draws / frames, forwardStats.instances / frames, forwardStats.tris / frames / 1e6);
            System.out.printf("[lights] selected=%d scanned-candidates=%d%n",
                selectedLightCount, localLights.getLastScannedCount());
            System.out.printf("[lod] L0 d/i/t=%.0f/%.0f/%.2fM L1=%.0f/%.0f/%.2fM L2=%.0f/%.0f/%.2fM L3=%.0f/%.0f/%.2fM L4=%.0f/%.0f/%.2fM%n",
                opaqueStats.lodDraws[0] / frames, opaqueStats.lodInstances[0] / frames, opaqueStats.lodTris[0] / frames / 1e6,
                opaqueStats.lodDraws[1] / frames, opaqueStats.lodInstances[1] / frames, opaqueStats.lodTris[1] / frames / 1e6,
                opaqueStats.lodDraws[2] / frames, opaqueStats.lodInstances[2] / frames, opaqueStats.lodTris[2] / frames / 1e6,
                opaqueStats.lodDraws[3] / frames, opaqueStats.lodInstances[3] / frames, opaqueStats.lodTris[3] / frames / 1e6,
                opaqueStats.lodDraws[4] / frames, opaqueStats.lodInstances[4] / frames, opaqueStats.lodTris[4] / frames / 1e6);
            System.out.printf("[tree-lod] L0=%.0f/%.0f/%.2fM L1=%.0f/%.0f/%.2fM L2=%.0f/%.0f/%.2fM L3=%.0f/%.0f/%.2fM card=%.0f/%.0f/%.2fM%n",
                opaqueStats.treeDraws[0] / frames, opaqueStats.treeInstances[0] / frames, opaqueStats.treeTris[0] / frames / 1e6,
                opaqueStats.treeDraws[1] / frames, opaqueStats.treeInstances[1] / frames, opaqueStats.treeTris[1] / frames / 1e6,
                opaqueStats.treeDraws[2] / frames, opaqueStats.treeInstances[2] / frames, opaqueStats.treeTris[2] / frames / 1e6,
                opaqueStats.treeDraws[3] / frames, opaqueStats.treeInstances[3] / frames, opaqueStats.treeTris[3] / frames / 1e6,
                opaqueStats.treeDraws[4] / frames, opaqueStats.treeInstances[4] / frames, opaqueStats.treeTris[4] / frames / 1e6);
            if (SKY_MODE == 3 && Boolean.getBoolean("artemis.skyDebug")) {
                float[] st = atmosphere.debugReadState((getFrameIndex() + 1) % ArtemisRenderingEngine.MAX_FRAMES_IN_FLIGHT);
                System.out.printf(java.util.Locale.ROOT,
                    "[atmo] h=%.2f el=%.1f direct=(%.3f,%.3f,%.3f) up=(%.3f,%.3f,%.3f) down=(%.3f,%.3f,%.3f) horizon=(%.3f,%.3f,%.3f) glow=%.3f disc=(%.2f,%.2f,%.2f)%n",
                    environment.hour, environment.sunElevationDeg, st[0], st[1], st[2], st[4], st[5], st[6], st[8], st[9], st[10],
                    st[12], st[13], st[14], st[15], st[16], st[17], st[18]);
            }
            cpuClassify = cpuCascade = cpuRecord = cpuWait = 0;
            cpuRecordOpaque = cpuRecordLight = cpuRecordForward = 0;
            cpuGeometryWorkerMax = cpuGeometryWorkerSum = 0;
            opaqueStats.clear(); forwardStats.clear();
            cpuFrames = 0;
        }
    }

    private void closeGeometryWorkers() throws InterruptedException, java.util.concurrent.ExecutionException {
        for (int worker = 0; worker < geometryWorkerExecutors.size(); worker++) {
            ExecutorService workerExecutor = geometryWorkerExecutors.get(worker);
            final int workerIndex = worker;
            workerExecutor.submit(() -> {
                for (SecondaryCommandBuffer buffer : geometryChunkCommandBuffers.get(workerIndex)) {
                    buffer.close();
                }
                List<CommandPool> pools = entityRenderer.getDedicatedSecondaryCommandPools("G3WorldChunk" + workerIndex);
                if (pools != null) {
                    for (CommandPool pool : pools) {
                        pool.close();
                    }
                }
                return null;
            }).get();
        }
        for (ExecutorService workerExecutor : geometryWorkerExecutors) {
            workerExecutor.shutdown();
        }
    }

    @Override
    public void close() throws Exception {
        closeGeometryWorkers();
        for (VulkanBuffer b : uniformBuffers) {
            b.close();
        }
        if (localLights != null) localLights.close();
        if (atmosphere != null) atmosphere.close();
        if (skyBox != null) skyBox.close();
        if (shadowMap != null) shadowMap.close();
        world.close();
    }
}
