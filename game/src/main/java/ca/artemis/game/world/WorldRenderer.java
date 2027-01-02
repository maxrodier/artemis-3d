package ca.artemis.game.world;

import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.List;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VkCommandBuffer;

import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.engine.render.scene.InstanceLayout;
import ca.artemis.engine.render.scene.InstanceStreamStats;
import ca.artemis.engine.render.scene.RecordStats;
import ca.artemis.vulkan.api.commands.SecondaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.engine.render.vulkan.ShaderProgram;

/**
 * Per-frame world rendering state: frustum-culled visible instances compacted into
 * bounded contiguous spans, the draw recording with the opaque-then-blend global
 * ordering, and the sun shadow cascade caster streams.
 * Instance transforms never change after loading; every frame {@link #classify}
 * rewrites the visible subset into this frame's mapped buffer.
 */
public class WorldRenderer {

    public static final float VEGETATION_FADE_DISTANCE = Float.parseFloat(System.getProperty("artemis.vegetationFadeDistance", "150"));

    /** Distance (world units) at which an instance switches to its LOD1 mesh. */
    public static final float LOD_DISTANCE = 2200.0f;
    /** impostor when (instance radius / camera distance) falls below this. */
    public static final float IMPOSTOR_SCREEN_RATIO = Float.parseFloat(System.getProperty("artemis.impostorRatio", "0.025"));
    /** LOD1 when (instance radius / camera distance) falls below this (angular-size switch). */
    public static final float LOD_SCREEN_RATIO = Float.parseFloat(System.getProperty("artemis.lodRatio", "0.08"));
    public static final float CULL_SCREEN_RATIO = Float.parseFloat(System.getProperty("artemis.cullRatio", "0.001"));

    /** Forced tree mesh level for inspection; -1 = automatic angular selection. */
    public static final int TREE_LOD_FORCE = Integer.getInteger("artemis.treeLod", -1);
    /** Forced ordinary xlmsh mesh level for inspection; -1 = automatic projected-area selection. */
    public static final int MESH_LOD_FORCE = Integer.getInteger("artemis.meshLod", -1);
    private static final float TREE_LOD_RADIUS_SCALE = (float) Math.sqrt(Math.max(0.0, Double.parseDouble(System.getProperty("artemis.lodFactor", "1"))));
    /** Adanos treeCardRadius: 10 m in world units (centimetres). */
    private static final float TREE_CARD_RADIUS = 1000f;
    private static final int SPAN_STRIDE = 5;
    /** Adanos lod_transition_seconds. */
    private static final float FADE_SECONDS = Float.parseFloat(System.getProperty("artemis.lodFadeSeconds", "0.3"));
    private static final long CLOCK_ZERO = System.nanoTime();

    private final VulkanMemoryAllocator allocator;
    private final List<MeshSet> meshSets;
    private final WorldMaterials mats;

    // per-frame instance streams (MAX_FRAMES_IN_FLIGHT buffers, host mapped)
    private VulkanBuffer[] instanceBuffers;
    private FloatBuffer[] instanceViews;
    private long[] instanceAllocations;

    // shadow caster streams: [frame][cascade]; lod0 grows up from 0, lod1 grows down from shadowStreamCapacityInstances
    public static final int SHADOW_CASCADES = 4;
    /** The two nearest cascades use the same caster detail; each farther one steps down. */
    private static int shadowLodTier(int cascade) { return Math.max(0, cascade - 1); }
    private static final int[] CONFIGURED_SHADOW_CAPS = parseShadowCaps();

    private static int[] parseShadowCaps() {
        String configured = System.getProperty("artemis.shadowInstanceStreamCapacity", "65536,65536,131072,262144");
        String[] parts = configured.split(",");
        int[] caps = new int[SHADOW_CASCADES];
        try {
            if (parts.length == 1) {
                java.util.Arrays.fill(caps, Integer.parseInt(parts[0].trim()));
            } else {
                for (int i = 0; i < caps.length; i++) caps[i] = Integer.parseInt(parts[i].trim());
            }
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("artemis.shadowInstanceStreamCapacity must be one integer or one per cascade", e);
        }
        return caps;
    }
    private VulkanBuffer[][] shadowBuffers;
    private FloatBuffer[][] shadowViews;
    private long[][] shadowAllocations;
    private Span[][][] shadowSpans;     // [frame][cascade][meshSet * 2 + lod]
    private int totalInstances;
    private int streamCapacityInstances;
    private final int[] shadowStreamCapacityInstances = new int[SHADOW_CASCADES];
    private volatile int visibleStreamUsed;
    private volatile int visibleStreamOverflow;
    private volatile boolean visibleStreamSaturated;
    private final int[] levelInstanceCount = new int[SPAN_STRIDE];
    private final int[] spanWriteCount = new int[SPAN_STRIDE];

    // spans[frameIndex][meshSetIndex * 3 + lod] -> visible span in that frame's stream
    private final Span[][] spans = new Span[RenderingEngine.MAX_FRAMES_IN_FLIGHT][];



    public WorldRenderer(VulkanMemoryAllocator allocator, List<MeshSet> meshSets, WorldMaterials mats) {
        this.allocator = allocator;
        this.meshSets = meshSets;
        this.mats = mats;
    }

    /** Visible instance span inside a per-frame instance buffer (offset in floats). */
    private static class Span {
        int offset;
        int count;
    }


    public void allocateStreams(int totalInstances) {
        this.totalInstances = totalInstances;
        long requiredInstances = 0;
        for (MeshSet ms : meshSets) {
            ms.drawKind = new byte[ms.instanceCount];
            ms.visibleIndices = new int[ms.instanceCount];
            // LOD chains can emit both sides of a crossfade; single-level chains emit at most one copy.
            requiredInstances += (renderLevels(ms) != null ? 2L : 1L) * ms.instanceCount;
        }
        int configuredCapacity = Integer.getInteger("artemis.instanceStreamCapacity", 262_144);
        streamCapacityInstances = configuredCapacity <= 0
            ? (int) Math.min(Integer.MAX_VALUE, requiredInstances)
            : (int) Math.min(requiredInstances, configuredCapacity);
        int floats = streamCapacityInstances * InstanceLayout.GPU_INSTANCE_FLOATS;
        instanceBuffers = new VulkanBuffer[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
        instanceViews = new FloatBuffer[RenderingEngine.MAX_FRAMES_IN_FLIGHT];
        instanceAllocations = new long[RenderingEngine.MAX_FRAMES_IN_FLIGHT];

        PointerBuffer pps = MemoryUtil.memAllocPointer(RenderingEngine.MAX_FRAMES_IN_FLIGHT);
        for (int f = 0; f < RenderingEngine.MAX_FRAMES_IN_FLIGHT; f++) {
            instanceBuffers[f] = new VulkanBuffer.Builder()
                .setLength(floats).setSize(4)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)
                .setMemoryIntent(MemoryIntent.HOST_VISIBLE)
                .build(allocator);

            Vma.vmaMapMemory(allocator.getHandle(), instanceBuffers[f].getAllocationHandle(), pps);
            instanceViews[f] = pps.getFloatBuffer(0, floats);
            instanceAllocations[f] = instanceBuffers[f].getAllocationHandle();
        }
        int frames = RenderingEngine.MAX_FRAMES_IN_FLIGHT;
        for (int c = 0; c < SHADOW_CASCADES; c++) shadowStreamCapacityInstances[c] = Math.max(1, CONFIGURED_SHADOW_CAPS[c]);
        shadowBuffers = new VulkanBuffer[frames][SHADOW_CASCADES];
        shadowViews = new FloatBuffer[frames][SHADOW_CASCADES];
        shadowAllocations = new long[frames][SHADOW_CASCADES];
        shadowSpans = new Span[frames][SHADOW_CASCADES][meshSets.size() * 2];
        for (int f = 0; f < frames; f++) {
            for (int c = 0; c < SHADOW_CASCADES; c++) {
                shadowBuffers[f][c] = new VulkanBuffer.Builder()
                    .setLength(shadowStreamCapacityInstances[c] * InstanceLayout.GPU_INSTANCE_FLOATS).setSize(4)
                    .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)
                    .setMemoryIntent(MemoryIntent.HOST_VISIBLE)
                    .build(allocator);
                Vma.vmaMapMemory(allocator.getHandle(), shadowBuffers[f][c].getAllocationHandle(), pps);
                shadowViews[f][c] = pps.getFloatBuffer(0, shadowStreamCapacityInstances[c] * InstanceLayout.GPU_INSTANCE_FLOATS);
                shadowAllocations[f][c] = shadowBuffers[f][c].getAllocationHandle();
                for (int i = 0; i < shadowSpans[f][c].length; i++) shadowSpans[f][c][i] = new Span();
            }
        }
        MemoryUtil.memFree(pps);
        for (int f = 0; f < RenderingEngine.MAX_FRAMES_IN_FLIGHT; f++) {
            spans[f] = new Span[meshSets.size() * SPAN_STRIDE];
            for (int i = 0; i < spans[f].length; i++) spans[f][i] = new Span();
        }
        if (streamCapacityInstances < requiredInstances) {
            System.out.println("[world] instance stream capacity " + streamCapacityInstances
                + " instances for worst-case population " + requiredInstances
                + "; overflow will be dropped deterministically");
        }
    }

    // ---------- per-frame classification ----------

    /**
     * Frustum-cull all instances against the view and split them into LOD0/LOD1
     * streams written into this frame's mapped instance buffer.
     *
     * @param view        view matrix (16 floats, column-major)
     * @param tanHalfFovY tan(fovY/2)
     * @param aspect      viewport aspect
     * @param zNear/zFar  projection range
     * @param camX/Y/Z    camera world position
     * @param frameIndex  frame-in-flight index
     */
    public void classify(float[] view, float tanHalfFovY, float aspect, float zNear, float zFar,
                         float camX, float camY, float camZ, int frameIndex) {
        long t0 = System.nanoTime();
        FloatBuffer out = instanceViews[frameIndex];
        Span[] sp = spans[frameIndex];
        float tanX = tanHalfFovY * aspect;
        float cosX = (float) (1.0 / Math.sqrt(1.0 + tanX * tanX));
        float sinX = tanX * cosX;
        float cosY = (float) (1.0 / Math.sqrt(1.0 + tanHalfFovY * tanHalfFovY));
        float sinY = tanHalfFovY * cosY;

        float now = (float) ((System.nanoTime() - CLOCK_ZERO) / 1e9);
        int scannedCells = 0;
        int scannedInstances = 0;
        int visibleSources = 0;
        int streamCursor = 0;
        int streamOverflow = 0;
        boolean streamFullyOccupied = false;

        // First pass: cull once, compact visible source indices, update LOD/crossfade
        // state, and count the exact number of output instances required per span.
        for (int mi = 0; mi < meshSets.size(); mi++) {
            MeshSet ms = meshSets.get(mi);
            float[] inst = ms.instances;
            int n = ms.instanceCount;
            boolean hasLod1 = ms.lod1 != null;
            GpuMesh[] levels = renderLevels(ms);

            java.util.Arrays.fill(levelInstanceCount, 0);
            ms.visibleCount = 0;
            int cells = ms.cellFirst != null ? ms.cellFirst.length : 1;
            for (int c = 0; c < cells; c++) {
                int iBeg = 0, iEnd = n;
                if (ms.cellFirst != null) {
                    float[] cs = ms.cellSphere;
                    float cpx = cs[c*4], cpy = cs[c*4+1], cpz = cs[c*4+2], cr = cs[c*4+3];
                    float cvx = view[0]*cpx + view[4]*cpy + view[8]*cpz + view[12];
                    float cvy = view[1]*cpx + view[5]*cpy + view[9]*cpz + view[13];
                    float cvz = view[2]*cpx + view[6]*cpy + view[10]*cpz + view[14];
                    float ct = -cvz;
                    if (ct + cr < zNear || ct - cr > zFar) continue;
                    if (-cosX*cvx - sinX*cvz < -cr) continue;
                    if ( cosX*cvx - sinX*cvz < -cr) continue;
                    if (-cosY*cvy - sinY*cvz < -cr) continue;
                    if ( cosY*cvy - sinY*cvz < -cr) continue;
                    iBeg = ms.cellFirst[c]; iEnd = iBeg + ms.cellCount[c];
                }
                scannedCells++;
                for (int i = iBeg; i < iEnd; i++) {
                    scannedInstances++;
                    int src = i * InstanceLayout.CPU_INSTANCE_FLOATS;
                    // world-space bounds center + radius (precomputed at load)
                    float px = inst[src + InstanceLayout.BOUNDS_CENTER], py = inst[src + InstanceLayout.BOUNDS_CENTER + 1], pz = inst[src + InstanceLayout.BOUNDS_CENTER + 2];
                    float radius = inst[src + InstanceLayout.BOUNDS_RADIUS];

                    // world -> view space (rotation+translation part of view matrix)
                    float vx = view[0]*px + view[4]*py + view[8]*pz + view[12];
                    float vy = view[1]*px + view[5]*py + view[9]*pz + view[13];
                    float vz = view[2]*px + view[6]*py + view[10]*pz + view[14];

                    float t = -vz; // distance ahead of camera
                    // cull only when the sphere lies ENTIRELY past a plane:
                    // near: far edge (t+r) still closer than near; far: near edge (t-r) beyond far
                    if (t + radius < zNear || t - radius > zFar) continue;
                    // exact sphere-vs-plane frustum test. the previous approximation
                    // (|vx| < t*tanX + radius) wrongly culled large geometry once its
                    // center passed behind the camera plane, because negative t
                    // SHRANK the allowance — visible as terrain vanishing at screen edges
                    if (-cosX*vx - sinX*vz < -radius) continue; // right plane
                    if ( cosX*vx - sinX*vz < -radius) continue; // left plane
                    if (-cosY*vy - sinY*vz < -radius) continue; // top plane
                    if ( cosY*vy - sinY*vz < -radius) continue; // bottom plane

                    float dx = px - camX, dy = py - camY, dz = pz - camZ;
                    float d2 = dx*dx + dy*dy + dz*dz;
                    if (ms.paintedVegetation) {
                        // The color and shadow shaders both fade painted vegetation to zero at
                        // the configured distance. Do not compact or draw instances that cannot contribute a pixel.
                        float grassLimit = VEGETATION_FADE_DISTANCE + radius;
                        if (d2 >= grassLimit * grassLimit) continue;
                    }
                    if (levels != null) {
                        if (radius * radius < CULL_SCREEN_RATIO * CULL_SCREEN_RATIO * d2) continue;
                        int sel = ms.treeLevels != null ? treeLevel(ms, i, radius, d2) : meshLevel(ms, i, radius, d2);
                        boolean forced = ms.treeLevels != null ? TREE_LOD_FORCE >= 0 : MESH_LOD_FORCE >= 0;
                        int cur = ms.lodState[i];
                        int from = -1;
                        if (forced || FADE_SECONDS <= 0f || cur < 0 || ms.lodSeen[i] < 0f || now - ms.lodSeen[i] > 0.5f) {
                            ms.lodState[i] = (byte) sel;
                            ms.lodFadeFrom[i] = -1;
                        } else {
                            from = ms.lodFadeFrom[i];
                            float prog = from >= 0 ? Math.min(1f, (now - ms.lodFadeStart[i]) / FADE_SECONDS) : 1f;
                            if (prog >= 1f) from = -1;
                            if (sel != cur) {
                                if (from < 0) { from = cur; ms.lodFadeStart[i] = now; }
                                else if (sel == from) { from = cur; ms.lodFadeStart[i] = now - (1f - prog) * FADE_SECONDS; }
                                else { if (prog >= 0.5f) from = cur; ms.lodFadeStart[i] = now; }
                                ms.lodState[i] = (byte) sel;
                            }
                            ms.lodFadeFrom[i] = (byte) from;
                        }
                        ms.lodSeen[i] = now;
                        ms.visibleIndices[ms.visibleCount++] = i;
                        visibleSources++;
                        levelInstanceCount[ms.lodState[i]]++;
                        if (ms.lodFadeFrom[i] >= 0) {
                            levelInstanceCount[ms.lodFadeFrom[i]]++;
                        }
                        continue;
                    }

                    int spanIndex = 0;
                    if (ms.lod2 != null && radius * radius < IMPOSTOR_SCREEN_RATIO * IMPOSTOR_SCREEN_RATIO * d2) {
                        spanIndex = 2;
                    } else if (ms.lod2 == null && radius * radius < CULL_SCREEN_RATIO * CULL_SCREEN_RATIO * d2) {
                        continue;
                    } else if (hasLod1 && (d2 > LOD_DISTANCE * LOD_DISTANCE
                            || radius * radius < LOD_SCREEN_RATIO * LOD_SCREEN_RATIO * d2)) {
                        spanIndex = 1;
                    }
                    ms.drawKind[i] = (byte) (spanIndex + 1);
                    ms.visibleIndices[ms.visibleCount++] = i;
                    visibleSources++;
                    levelInstanceCount[spanIndex]++;
                }
            }

            // Second pass for this mesh set: assign contiguous bounded spans, then copy only
            // the compacted visible list. Span ordering is deterministic; when the configured
            // capacity is exhausted, later instances/spans are dropped rather than wrapping.
            int base = mi * SPAN_STRIDE;
            int cursorBeforeMesh = streamCursor;
            for (int lv = 0; lv < SPAN_STRIDE; lv++) {
                int count = 0;
                if (levels != null) {
                    count = lv < levels.length ? levelInstanceCount[lv] : 0;
                } else if (lv < 3) {
                    count = levelInstanceCount[lv];
                }
                int writable = Math.min(count, streamCapacityInstances - streamCursor);
                sp[base + lv].offset = streamCursor * InstanceLayout.GPU_INSTANCE_FLOATS;
                sp[base + lv].count = writable;
                streamCursor += writable;
                streamOverflow += count - writable;
                spanWriteCount[lv] = 0;
            }

            for (int vi = 0; vi < ms.visibleCount; vi++) {
                int i = ms.visibleIndices[vi];
                int src = i * InstanceLayout.CPU_INSTANCE_FLOATS;
                if (levels != null) {
                    int cur = ms.lodState[i];
                    int from = ms.lodFadeFrom[i];
                    float prog = from >= 0 ? Math.min(1f, (now - ms.lodFadeStart[i]) / FADE_SECONDS) : 1f;
                    int dstSpan = base + cur;
                    if (spanWriteCount[cur] < sp[dstSpan].count) {
                        int slot = sp[dstSpan].offset + spanWriteCount[cur] * InstanceLayout.GPU_INSTANCE_FLOATS;
                        out.put(slot, inst, src, InstanceLayout.GPU_INSTANCE_FLOATS);
                        out.put(slot + InstanceLayout.META_FADE, from >= 0 ? 1f + prog : 0f);
                        spanWriteCount[cur]++;
                    }
                    if (from >= 0) {
                        dstSpan = base + from;
                        if (spanWriteCount[from] < sp[dstSpan].count) {
                            int slot = sp[dstSpan].offset + spanWriteCount[from] * InstanceLayout.GPU_INSTANCE_FLOATS;
                            out.put(slot, inst, src, InstanceLayout.GPU_INSTANCE_FLOATS);
                            out.put(slot + InstanceLayout.META_FADE, -(1f + prog));
                            spanWriteCount[from]++;
                        }
                    }
                } else {
                    int spanIndex = ms.drawKind[i] - 1;
                    int dstSpan = base + spanIndex;
                    if (spanWriteCount[spanIndex] < sp[dstSpan].count) {
                        int slot = sp[dstSpan].offset + spanWriteCount[spanIndex] * InstanceLayout.GPU_INSTANCE_FLOATS;
                        out.put(slot, inst, src, InstanceLayout.GPU_INSTANCE_FLOATS);
                        spanWriteCount[spanIndex]++;
                    }
                }
            }
            if (cursorBeforeMesh == streamCursor && ms.visibleCount != 0) {
                // Keep the invariant explicit for future streaming diagnostics: a visible mesh
                // may contribute no bytes only when the global bounded stream is already full.
                streamFullyOccupied = true;
            }
        }

        // ensure GPU sees the writes (CPU_TO_GPU may be non-coherent)
        Vma.vmaFlushAllocation(allocator.getHandle(), instanceAllocations[frameIndex], 0, VK11.VK_WHOLE_SIZE);
        visibleStreamUsed = streamCursor;
        visibleStreamOverflow = streamOverflow;
        visibleStreamSaturated = streamOverflow != 0 || streamFullyOccupied;

        classifyNanos += System.nanoTime() - t0;
        if (++classifyFrames % 300 == 0) {
            System.out.printf("[world] classify %.1f ms, sources %d/%d, stream %d/%d, scanned %d instances in %d cells, overflow %d%s%n",
                classifyNanos / 1e6 / classifyFrames, visibleSources, totalInstances, streamCursor, streamCapacityInstances,
                scannedInstances, scannedCells, streamOverflow, streamFullyOccupied ? ", saturated" : "");
            classifyNanos = 0; classifyFrames = 0;
        }
    }

    private static GpuMesh[] renderLevels(MeshSet ms) {
        return ms.treeLevels != null ? ms.treeLevels : ms.meshLevels;
    }

    /**
     * Thin vegetation and camera/impostor cards are intended to remain visible from
     * either side. Solid static architecture uses the culled pipeline instead: the
     * original meshes stack hidden underside sheets (notably thatch) just above some
     * outer sheets, and rendering both sides lets those hidden sheets win depth.
     */
    private static final boolean STATIC_BACKFACE_CULL = Boolean.parseBoolean(System.getProperty("artemis.staticCull", "true"));

    static boolean twoSidedRange(MeshSet ms, Material material, int lod) {
        if (!STATIC_BACKFACE_CULL) return true;
        if (ms.paintedVegetation) return true;
        if ((material.graphMode & (16 | 64 | 128)) != 0) return true;
        if (ms.treeLevels != null) return lod == ms.treeMeshCount;
        return ms.meshLevels == null && ms.lod2 != null && lod == 2;
    }

    // Adanos static_cull_dx12.hlsl meshLodStage thresholds. Projected area is
    // pi * (sphereRadius / cameraDistance)^2, dimensionless in either cm or m.
    private static final float[] MESH_LOD_AREAS = {
        Float.intBitsToFloat(0x3e800000), Float.intBitsToFloat(0x3d28f5c3),
        Float.intBitsToFloat(0x3bfffbce), Float.intBitsToFloat(0x3b5f47fa),
        Float.intBitsToFloat(0x3a79096c)
    };
    private static final float ORIGINAL_PI = Float.intBitsToFloat(0x40490fdb);

    private static int meshLodStage(float area, int count) {
        int stage = 0;
        if (area <= MESH_LOD_AREAS[0]) {
            for (int i = 0; i < 4; i++) {
                if (area <= MESH_LOD_AREAS[i] && area > MESH_LOD_AREAS[i + 1]) {
                    stage = i;
                    break;
                }
            }
        }
        if (area < MESH_LOD_AREAS[4]) stage = count - 1;
        return Math.min(stage, count - 1);
    }

    /**
     * Adanos ordinary mesh LOD selection (world/mesh_lod.hpp as reproduced by
     * static_cull_dx12.hlsl): projected sphere area, xlmsh LoDScale, and the
     * original 1.21/0.81 hysteresis band around the level currently shown.
     */
    private static int meshLevel(MeshSet ms, int instance, float bounds, float d2) {
        int count = ms.meshLevels.length;
        if (MESH_LOD_FORCE >= 0) return Math.min(MESH_LOD_FORCE, count - 1);
        float depth = (float) Math.sqrt(d2);
        if (depth == 0f) depth = Float.intBitsToFloat(0x3727c5ac);
        float ratio = bounds / depth;
        float area = ratio * ORIGINAL_PI * ratio;
        area = Math.max(0f, Math.min(1f, area));
        float scaled = area * ms.meshLodScale;
        int level = meshLodStage(scaled, count);
        int shown = ms.lodState[instance];
        if (shown >= 0 && shown < count) {
            int nearer = meshLodStage(scaled * 1.21f, count);
            int farther = meshLodStage(scaled * 0.81f, count);
            level = Math.max(Math.min(shown, Math.max(nearer, farther)), Math.min(nearer, farther));
        }
        return level;
    }

    private static float treeThreshold(MeshSet ms, int level, float cardFloor) {
        if (ms.treeMeshCount < ms.treeLevels.length && level == ms.treeMeshCount - 1) return cardFloor;
        return Math.max(0.2f / (1 << level), cardFloor);
    }

    /**
     * Adanos angular tree LOD (tree_cull_dx12.hlsl): coarsen while distance*threshold(level)
     * exceeds radius*1.1, refine while distance*threshold(level-1) is below radius*0.9. The
     * last mesh level hands over to the impostor card at the card floor. Starts from the
     * instance's current target level (lodState) for hysteresis; does not modify state.
     */
    private static int treeLevel(MeshSet ms, int instance, float bounds, float d2) {
        int last = ms.treeLevels.length - 1;
        if (TREE_LOD_FORCE >= 0) return Math.min(TREE_LOD_FORCE, last);
        float radius = bounds * TREE_LOD_RADIUS_SCALE;
        float dist = (float) Math.sqrt(d2);
        float cardFloor = 0.025f * (float) Math.sqrt(Math.max(1f, bounds / TREE_CARD_RADIUS));
        int level = ms.lodState[instance];
        float up = level >= 0 ? 1.1f : 1f;
        if (level < 0) level = 0;
        while (level < last && dist * treeThreshold(ms, level, cardFloor) > radius * up) level++;
        while (level > 0 && dist * treeThreshold(ms, level - 1, cardFloor) < radius * 0.9f) level--;
        return level;
    }

    private static GpuMesh shadowPrimary(MeshSet ms) {
        return ms.treeLevels != null && TREE_LOD_FORCE >= 0 ? ms.treeLevels[Math.min(TREE_LOD_FORCE, ms.treeMeshCount - 1)] : ms.lod0;
    }

    private static GpuMesh shadowAlt(MeshSet ms, int cascade) {
        if (ms.treeLevels != null) {
            return TREE_LOD_FORCE >= 0 ? null : ms.treeLevels[Math.min(Math.max(1, shadowLodTier(cascade)), ms.treeMeshCount - 1)];
        }
        if (ms.meshLevels != null) {
            return ms.meshLevels[Math.min(Math.max(1, shadowLodTier(cascade)), ms.meshLevels.length - 1)];
        }
        return shadowLodTier(cascade) >= 2 && ms.shadowProxy != null ? ms.shadowProxy : ms.lod1;
    }

    private long classifyNanos;
    private int classifyFrames;


    // ---------- drawing ----------

    /** passMask: bit0 = opaque pass, bit1 = blend/forward pass. */
    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer cb, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, int passMask) {
        return record(stack, cb, shaderProgram, frameSets, frameIndex, time, passMask, 0, meshSets.size());
    }

    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer cb, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, int passMask, int meshBegin, int meshEnd) {
        return record(stack, cb, shaderProgram, frameSets, frameIndex, time, passMask, meshBegin, meshEnd, 1);
    }

    public RecordStats record(MemoryStack stack, SecondaryCommandBuffer cb, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, int passMask, int meshBegin, int meshEnd, int meshStride) {
        GraphicsPipeline pipeline = shaderProgram.getGraphicsPipeline();
        GraphicsPipeline twoSidedPipeline = ((ca.artemis.engine.render.entity.EntityShaderProgram) shaderProgram).getTwoSidedPipeline();
        GraphicsPipeline blendPipeline = ((ca.artemis.engine.render.entity.EntityShaderProgram) shaderProgram).getBlendPipeline();
        GraphicsPipeline additivePipeline = ((ca.artemis.engine.render.entity.EntityShaderProgram) shaderProgram).getAdditivePipeline();
        long layout = pipeline.getPipelineLayout();
        VulkanBuffer instBuf = instanceBuffers[frameIndex];
        Span[] sp = spans[frameIndex];

        LongBuffer pBuffers = stack.callocLong(2);
        LongBuffer pOffsets = stack.callocLong(2);
        LongBuffer pSet = stack.callocLong(1);
        FloatBuffer pc = stack.callocFloat(11);
        RecordStats stats = new RecordStats();

      for (int blendPass = 0; blendPass < 2; blendPass++) {
        if ((passMask & (1 << blendPass)) == 0) continue;
        GraphicsPipeline boundPipeline = null;
        long boundSet = -1;
        int biasState = -1;
        for (int mi = meshBegin; mi < meshEnd; mi += meshStride) {
            MeshSet ms = meshSets.get(mi);
            if (blendPass == 0 ? !ms.hasOpaque : !ms.hasBlend) continue;
            int base = mi * SPAN_STRIDE;

            // LOD0, LOD1, impostor (non-trees); mesh levels 0..3 (trees)
            for (int lod = 0; lod < SPAN_STRIDE; lod++) {
                Span span = sp[base + lod];
                if (span.count == 0) continue;
                GpuMesh[] levels = renderLevels(ms);
                GpuMesh g = levels != null ? (lod < levels.length ? levels[lod] : null)
                    : lod == 0 ? ms.lod0 : lod == 1 ? ms.lod1 : lod == 2 ? ms.lod2 : null;
                if (g == null) continue;

                // binding 0 = mesh verts, binding 1 = this frame's instance stream at span offset
                pBuffers.put(0, g.vertexBuffer.getHandle());
                pBuffers.put(1, instBuf.getHandle());
                pOffsets.put(0, 0L);
                pOffsets.put(1, (long) span.offset * 4);
                VK11.vkCmdBindVertexBuffers(cb.getCommandBuffer(), 0, pBuffers, pOffsets);
                VK11.vkCmdBindIndexBuffer(cb.getCommandBuffer(), g.indexBuffer.getHandle(), 0, VK11.VK_INDEX_TYPE_UINT32);

                int statLod = ms.treeLevels != null && lod == ms.treeMeshCount ? 4 : lod;
                boolean spanDrawn = false;
                for (int r = 0; r < g.rangeFirst.length; r++) {
                    Material material = mats.materials.get(g.rangeMaterial[r]);
                    boolean forwardRange = material.blend || g.rangeMaterial[r] == mats.waterMaterialIndex;
                    if (forwardRange != (blendPass == 1)) continue;
                    GraphicsPipeline wantedPipeline = blendPass == 0
                        ? (twoSidedRange(ms, material, lod) && twoSidedPipeline != null ? twoSidedPipeline : pipeline)
                        : material.additive && additivePipeline != null ? additivePipeline : blendPipeline;
                    if (wantedPipeline != boundPipeline) {
                        cb.bindPipelineCmd(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, wantedPipeline);
                        boundPipeline = wantedPipeline;
                    }
                    DescriptorSet set = frameSets[0];
                    long setHandle = set.getHandle();
                    if (setHandle != boundSet) {
                        pSet.put(0, setHandle);
                        VK11.vkCmdBindDescriptorSets(cb.getCommandBuffer(), VK11.VK_PIPELINE_BIND_POINT_GRAPHICS,
                            layout, 0, pSet, null);
                        boundSet = setHandle;
                    }
                    // reversed-Z: positive bias increases depth, pulling water and authored
                    // UseDepthBias materials toward the camera so they win coplanar depth ties
                    boolean isWater = g.rangeMaterial[r] == mats.waterMaterialIndex;
                    boolean biased = isWater || material.useDepthBias;
                    int wantedBias = biased ? 1 : 0;
                    if (wantedBias != biasState) {
                        VK11.vkCmdSetDepthBias(cb.getCommandBuffer(), biased ? 2.0f : 0.0f, 0.0f,
                            biased ? 2.0f : 0.0f);
                        biasState = wantedBias;
                    }
                    // push constants: uTime, uWater flag (vertex-stage wave displacement)
                    float pc1 = ms.treeLevels != null ? (lod == ms.treeMeshCount ? 3.0f : 0.0f)
                        : levels == null && lod == 2 ? 2.0f : isWater ? 1.0f : 0.0f;
                    pc.put(0, time);
                    pc.put(1, pc1);
                    pc.put(2, material.maskRef);
                    pc.put(3, material.blend ? 1.0f : 0.0f);
                    pc.put(4, material.uvScales[0]);
                    pc.put(5, material.uvScales[1]);
                    pc.put(6, material.uvScales[2]);
                    pc.put(7, material.uvScales[3]);
                    pc.put(8, material.graphMode | ms.graphModeBits);
                    pc.put(9, g.rangeMaterial[r]);
                    pc.put(10, VEGETATION_FADE_DISTANCE);
                    VK11.vkCmdPushConstants(cb.getCommandBuffer(), layout,
                        VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                    VK11.vkCmdDrawIndexed(cb.getCommandBuffer(), g.rangeCount[r], span.count,
                        g.rangeFirst[r], 0, 0);
                    stats.draws++;
                    if (ms.treeLevels != null) stats.treeDraws[statLod]++; else stats.lodDraws[lod]++;
                    spanDrawn = true;
                    long tris = (long) (g.rangeCount[r] / 3) * span.count;
                    stats.tris += tris;
                    if (ms.treeLevels != null) stats.treeTris[statLod] += tris; else stats.lodTris[lod] += tris;
                    if (mats.materials.get(g.rangeMaterial[r]).maskRef > 0f || blendPass == 1) stats.alphaTris += tris;
                }
                if (spanDrawn) {
                    stats.instances += span.count;
                    if (ms.treeLevels != null) stats.treeInstances[statLod] += span.count; else stats.lodInstances[lod] += span.count;
                }
              }
            }
        }
        return stats;
    }


    // ---------- sun shadow cascades ----------

    /**
     * Collect shadow casters for one cascade: instances whose bounding sphere intersects the
     * cascade's orthographic box. lv = light view matrix (column-major), the box covers
     * |x|,|y| <= half and light-space distance d = -z in [dNear, dFar]. Small instances (< minRadius)
     * are skipped; cascades >= 2 use LOD1 where available. Impostors never cast shadows.
     */
    public void classifyShadow(int frame, int cascade, float[] lv, float half, float dNear, float dFar, float minRadius,
                               float camX, float camY, float camZ) {
        FloatBuffer out = shadowViews[frame][cascade];
        Span[] sp = shadowSpans[frame][cascade];
        int cascadeCapacityFloats = shadowStreamCapacityInstances[cascade] * InstanceLayout.GPU_INSTANCE_FLOATS;
        int front = 0, back = cascadeCapacityFloats;
        int scannedCells = 0, scannedInstances = 0, overflow = 0;
        for (int mi = 0; mi < meshSets.size(); mi++) {
            MeshSet ms = meshSets.get(mi);
            if (ms.backdrop || !ms.hasOpaque) {
                sp[mi * 2].count = 0;
                sp[mi * 2 + 1].count = 0;
                continue;
            }
            float[] inst = ms.instances;
            GpuMesh alt = shadowAlt(ms, cascade);
            boolean hasLod1 = alt != null;
            int lod0Start = front, cnt0 = 0, cnt1 = 0;
            int cells = ms.cellFirst != null ? ms.cellFirst.length : 1;
            for (int c = 0; c < cells; c++) {
                int iBeg = 0, iEnd = ms.instanceCount;
                if (ms.cellFirst != null) {
                    float cpx = ms.cellSphere[c*4], cpy = ms.cellSphere[c*4+1], cpz = ms.cellSphere[c*4+2], cr = ms.cellSphere[c*4+3];
                    if (!inLightBox(lv, cpx, cpy, cpz, cr, half, dNear, dFar)) continue;
                    iBeg = ms.cellFirst[c]; iEnd = iBeg + ms.cellCount[c];
                }
                scannedCells++;
                for (int i = iBeg; i < iEnd; i++) {
                    scannedInstances++;
                    int s = i * InstanceLayout.CPU_INSTANCE_FLOATS;
                    float px = inst[s + InstanceLayout.BOUNDS_CENTER], py = inst[s + InstanceLayout.BOUNDS_CENTER + 1], pz = inst[s + InstanceLayout.BOUNDS_CENTER + 2], r = inst[s + InstanceLayout.BOUNDS_RADIUS];
                    if (r < minRadius) continue;
                    if (!inLightBox(lv, px, py, pz, r, half, dNear, dFar)) continue;
                    if (ms.paintedVegetation) {
                        float dx = px - camX, dy = py - camY, dz = pz - camZ;
                        float grassLimit = VEGETATION_FADE_DISTANCE + r;
                        if (dx*dx + dy*dy + dz*dz >= grassLimit * grassLimit) continue;
                    }
                    if (front + InstanceLayout.GPU_INSTANCE_FLOATS > back) { overflow++; continue; } // stream full
                    boolean useLod1 = false;
                    if (hasLod1) {
                        float dx = px - camX, dy = py - camY, dz = pz - camZ;
                        useLod1 = shadowLodTier(cascade) >= 1 || r * r < LOD_SCREEN_RATIO * LOD_SCREEN_RATIO * (dx*dx + dy*dy + dz*dz);
                    }
                    if (useLod1) {
                        back -= InstanceLayout.GPU_INSTANCE_FLOATS;
                        out.put(back, inst, s, InstanceLayout.GPU_INSTANCE_FLOATS);
                        cnt1++;
                    } else {
                        out.put(front, inst, s, InstanceLayout.GPU_INSTANCE_FLOATS);
                        front += InstanceLayout.GPU_INSTANCE_FLOATS;
                        cnt0++;
                    }
                }
            }
            sp[mi * 2].offset = lod0Start; sp[mi * 2].count = cnt0;
            sp[mi * 2 + 1].offset = back; sp[mi * 2 + 1].count = cnt1;
        }
        Vma.vmaFlushAllocation(allocator.getHandle(), shadowAllocations[frame][cascade], 0, VK11.VK_WHOLE_SIZE);
        shadowStreamUsed[cascade] = front / InstanceLayout.GPU_INSTANCE_FLOATS + (cascadeCapacityFloats - back) / InstanceLayout.GPU_INSTANCE_FLOATS;
        shadowStreamOverflow[cascade] = overflow;
        shadowScannedInstances[cascade] = scannedInstances;
        shadowScannedCells[cascade] = scannedCells;
    }

    private static boolean inLightBox(float[] lv, float px, float py, float pz, float r, float half, float dNear, float dFar) {
        float xl = lv[0]*px + lv[4]*py + lv[8]*pz  + lv[12];
        float yl = lv[1]*px + lv[5]*py + lv[9]*pz  + lv[13];
        float d = -(lv[2]*px + lv[6]*py + lv[10]*pz + lv[14]);
        return Math.abs(xl) <= half + r && Math.abs(yl) <= half + r && d + r >= dNear && d - r <= dFar;
    }

    /** Record the depth-only caster draws for one cascade (inline into the shadow render pass). */
    public void recordShadow(MemoryStack stack, VkCommandBuffer cb, GraphicsPipeline pipeline,
                             DescriptorSet[] frameSets, int frame, int cascade, float[] lightVP) {
        long layout = pipeline.getPipelineLayout();
        VulkanBuffer instBuf = shadowBuffers[frame][cascade];
        Span[] sp = shadowSpans[frame][cascade];
        LongBuffer pBuffers = stack.callocLong(2);
        LongBuffer pOffsets = stack.callocLong(2);
        LongBuffer pSet = stack.callocLong(1);
        FloatBuffer pc = stack.callocFloat(20);
        for (int i = 0; i < 16; i++) pc.put(i, lightVP[i]);

        VK11.vkCmdBindPipeline(cb, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.getHandle());
        VK11.vkCmdSetDepthBias(cb, 1.25f, 0.0f, 1.75f);
        long boundSet = -1;
        int lastMaterial = -1;
        long sDraws = 0, sTris = 0, sInst = 0;
        for (int mi = 0; mi < meshSets.size(); mi++) {
            MeshSet ms = meshSets.get(mi);
            for (int lod = 0; lod < 2; lod++) {
                Span span = sp[mi * 2 + lod];
                if (span.count == 0) continue;
                GpuMesh g = lod == 0 ? shadowPrimary(ms) : shadowAlt(ms, cascade);
                if (g == null) continue;
                pBuffers.put(0, g.vertexBuffer.getHandle());
                pBuffers.put(1, instBuf.getHandle());
                pOffsets.put(0, 0L);
                pOffsets.put(1, (long) span.offset * 4);
                VK11.vkCmdBindVertexBuffers(cb, 0, pBuffers, pOffsets);
                VK11.vkCmdBindIndexBuffer(cb, g.indexBuffer.getHandle(), 0, VK11.VK_INDEX_TYPE_UINT32);
                for (int r = 0; r < g.rangeFirst.length; r++) {
                    int mat = g.rangeMaterial[r];
                    if (mats.materials.get(mat).blend || mat == mats.waterMaterialIndex) continue;
                    long setHandle = frameSets[0].getHandle();
                    if (setHandle != boundSet) {
                        pSet.put(0, setHandle);
                        VK11.vkCmdBindDescriptorSets(cb, VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, pSet, null);
                        boundSet = setHandle;
                    }
                    Material material = mats.materials.get(mat);
                    // the constants include the texture index, so they change with the material, not only with its cutoff
                    if (mat != lastMaterial) {
                        pc.put(16, material.maskRef);
                        pc.put(17, material.graphMode);
                        pc.put(18, mat);
                        pc.put(19, VEGETATION_FADE_DISTANCE);
                        VK11.vkCmdPushConstants(cb, layout, VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
                        lastMaterial = mat;
                    }
                    VK11.vkCmdDrawIndexed(cb, g.rangeCount[r], span.count, g.rangeFirst[r], 0, 0);
                    sDraws++;
                    sTris += (long) (g.rangeCount[r] / 3) * span.count;
                }
                sInst += span.count;
            }
        }
        if (++shadowStatFrames[cascade] % 120 == 0) {
            System.out.printf("[shadow] cascade %d: draws=%d instances=%d tris=%.2fM stream=%d/%d overflow=%d scanned=%d in %d cells%n",
                cascade, sDraws, sInst, sTris / 1e6, shadowStreamUsed[cascade], shadowStreamCapacityInstances[cascade],
                shadowStreamOverflow[cascade], shadowScannedInstances[cascade], shadowScannedCells[cascade]);
        }
    }

    private final int[] shadowStatFrames = new int[SHADOW_CASCADES];
    private final int[] shadowStreamUsed = new int[SHADOW_CASCADES];
    private final int[] shadowStreamOverflow = new int[SHADOW_CASCADES];
    private final int[] shadowScannedInstances = new int[SHADOW_CASCADES];
    private final int[] shadowScannedCells = new int[SHADOW_CASCADES];

    public InstanceStreamStats visibleStreamStats() {
        return new InstanceStreamStats(visibleStreamUsed, streamCapacityInstances, visibleStreamOverflow, visibleStreamSaturated);
    }

    public InstanceStreamStats shadowStreamStats(int cascade) {
        int overflow = shadowStreamOverflow[cascade];
        return new InstanceStreamStats(shadowStreamUsed[cascade], shadowStreamCapacityInstances[cascade], overflow, overflow != 0);
    }

    public void close() {
        if (shadowBuffers != null) {
            for (int f = 0; f < shadowBuffers.length; f++) {
                for (int c = 0; c < SHADOW_CASCADES; c++) {
                    Vma.vmaUnmapMemory(allocator.getHandle(), shadowAllocations[f][c]);
                    shadowBuffers[f][c].close();
                }
            }
        }
        if (instanceBuffers != null) {
            for (int f = 0; f < instanceBuffers.length; f++) {
                Vma.vmaUnmapMemory(allocator.getHandle(), instanceAllocations[f]);
                instanceBuffers[f].close();
            }
        }
    }
}
