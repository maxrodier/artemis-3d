package ca.artemis.game.world;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.vma.Vma;
import org.lwjgl.vulkan.VK11;

import ca.artemis.engine.anim.AnimationClip;
import ca.artemis.engine.anim.PoseSampler;
import ca.artemis.engine.render.RenderingEngine;
import ca.artemis.engine.render.scene.RecordStats;
import ca.artemis.vulkan.api.commands.SecondaryCommandBuffer;
import ca.artemis.vulkan.api.context.VulkanDevice;
import ca.artemis.vulkan.api.context.VulkanMemoryAllocator;
import ca.artemis.vulkan.api.descriptor.DescriptorType;
import ca.artemis.vulkan.api.descriptor.DescriptorSet;
import ca.artemis.vulkan.api.memory.MemoryIntent;
import ca.artemis.vulkan.api.memory.VulkanBuffer;
import ca.artemis.vulkan.api.pipeline.GraphicsPipeline;
import ca.artemis.engine.render.vulkan.ShaderProgram;
import ca.artemis.game.anim.CookedActor;
import ca.artemis.game.anim.CookedClip;

import static ca.artemis.game.world.GpuUploader.toByteBuffer;

/**
 * Skinned characters: cooked actor loading (hero body + modular head, wolf pack),
 * per-frame animation (pose sampling, bone palette SSBOs) and the skinned draw
 * recording. Owns the collision service the characters move against. Entities
 * share geometry streams where possible (the wolf pack) or palettes outright
 * (the hero's head rides the body's pose).
 */
public class SkinnedCharacters {

    private final VulkanDevice device;
    private final VulkanMemoryAllocator allocator;
    private final GpuUploader uploader;
    private final WorldTextures textures;
    private final WorldMaterials mats;

    public final List<SkinnedEntity> entities = new ArrayList<>();
    private static boolean skinnedDebugLogged = false;
    private TerrainHeight terrainHeight;

    public SkinnedCharacters(VulkanDevice device, VulkanMemoryAllocator allocator, GpuUploader uploader,
                             WorldTextures textures, WorldMaterials mats) {
        this.device = device;
        this.allocator = allocator;
        this.uploader = uploader;
        this.textures = textures;
        this.mats = mats;
    }

    public TerrainHeight terrain() {
        return terrainHeight;
    }

    // ---------- skinned entities (cooked animation assets) ----------

    private static final String ANIM_DIR = GpuWorld.ROOT + "/assets/cooked/anim";
    private static final String HERO_TEXTURE = GpuWorld.ROOT + "/decompiled/actors/player/textures_src/G3_Human_Hero_Body_Diffuse_S1.png";
    private static final float ANIM_FREEZE = Float.parseFloat(System.getProperty("artemis.animTime", "-1"));
    private long animLastNanos;

    /** Loads cooked skinned actors if present. Milestone set: the Hero body playing idle. */
    public void load() {
        Path cxact = Path.of(ANIM_DIR, "G3_Hero_Body_Player.cxact");
        if (!Files.exists(cxact)) {
            System.out.println("[world] no cooked anim assets in " + ANIM_DIR + " - no skinned entities");
            return;
        }
        try {
            terrainHeight = new TerrainHeight(Path.of(GpuWorld.COOKED_DIR));
        } catch (Exception ex) {
            System.out.println("[world] terrain height service unavailable: " + ex.getMessage());
            terrainHeight = null;
        }
        try {
            CookedActor actor = CookedActor.load(cxact);
            SkinnedEntity e = new SkinnedEntity(actor.skeleton.boneCount);
            e.actor = actor;
            e.indexCount = actor.indexCount;
            e.sampler = new PoseSampler(actor.skeleton);
            float[] pos = parseHeroPos();

            Path cxmot = Path.of(ANIM_DIR, "Hero_Stand_None_None_P0_Ambient_Loop_N_Fwd_00_%_02_P0_0.cxmot");
            if (Files.exists(cxmot)) {
                e.clip = CookedClip.load(cxmot, actor.skeleton);
            }
            // locomotion set for the character controller (all optional individually)
            ca.artemis.engine.anim.AnimationClip idle = e.clip;
            ca.artemis.engine.anim.AnimationClip walkClip = loadClip(actor, "Hero_Stand_None_None_P0_Move_Walk_N_Fwd_00_%_00_P0_160.cxmot");
            ca.artemis.engine.anim.AnimationClip runClip = loadClip(actor, "Hero_Stand_None_None_P0_Move_Run_N_Fwd_00_%_00_P0_400.cxmot");
            ca.artemis.engine.anim.AnimationClip jumpClip = loadClip(actor, "Hero_Stand_None_None_P0_Jump_Stand_N_Fwd_00_%_00_P0_0.cxmot");
            e.animController = new ca.artemis.game.anim.AnimController(idle, walkClip, runClip, jumpClip);
            e.animController.setSwimClips(
                loadClip(actor, "Hero_Swim_None_None_P0_Ambient_Loop_N_Fwd_00_%_00_P0_0.cxmot"),
                loadClip(actor, "Hero_Swim_None_None_P0_Move_Walk_N_Fwd_00_%_00_P0_150.cxmot"),
                loadClip(actor, "Hero_Swim_None_None_P0_Move_Run_N_Fwd_00_%_00_P0_400.cxmot"));
            e.hero = new HeroController(pos[0], pos[1], pos[2], e.animController);
            e.hero.terrain = terrainHeight;
            if (terrainHeight != null) {
                e.hero.snapToGround();
                pos[0] = e.hero.posX; pos[1] = e.hero.posY; pos[2] = e.hero.posZ;
                System.out.println("[world] hero snapped to ground z=" + pos[2]);
            }

            // geometry streams (same static vertex layout in binding 0, bone stream in binding 2)
            e.vertexBuffer = new VulkanBuffer.Builder()
                .setLength(actor.vertexCount).setSize(48)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(e.vertexBuffer, toByteBuffer(actor.vertices));

            e.indexBuffer = new VulkanBuffer.Builder()
                .setLength(actor.indexCount).setSize(4)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(e.indexBuffer, toByteBuffer(actor.indices));

            e.boneBuffer = new VulkanBuffer.Builder()
                .setLength(actor.vertexCount).setSize(16)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(e.boneBuffer, toByteBuffer(actor.boneData));

            // single-instance transform: host-visible, rewritten per frame from the hero
            // controller (translation + facing yaw on top of the mesh-local conversion)
            e.baseInstance = G3Transforms.instanceMatrix(null);
            e.instanceBuffer = new VulkanBuffer.Builder()
                .setLength(16).setSize(4)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)
                .setMemoryIntent(MemoryIntent.HOST_VISIBLE)
                .build(allocator);
            PointerBuffer ip = MemoryUtil.memAllocPointer(1);
            Vma.vmaMapMemory(allocator.getHandle(), e.instanceBuffer.getAllocationHandle(), ip);
            e.instanceView = ip.getFloatBuffer(0, 16);
            MemoryUtil.memFree(ip);
            e.instanceScratch[12] = pos[0]; e.instanceScratch[13] = pos[1]; e.instanceScratch[14] = pos[2];
            System.arraycopy(e.baseInstance, 0, e.instanceScratch, 0, 12);
            e.instanceScratch[15] = 1f;
            e.instanceView.put(e.instanceScratch).flip();
            uploader.flushUploads(); // nothing flushes after loadSkinnedEntities otherwise: doLoad's final flush already ran

            // hero diffuse texture as a regular material so the standard material path binds it
            Material heroMat = Files.exists(Path.of(HERO_TEXTURE))
                ? textures.uploadTexturePng("__hero__", Path.of(HERO_TEXTURE))
                : null;
            if (heroMat == null) {
                heroMat = textures.uploadTextureData("__hero__", 1, 1, ByteBuffer.wrap(new byte[]{(byte) 180, (byte) 120, (byte) 100, (byte) 255}));
            }
            mats.materials.add(heroMat);
            e.materialIndex = mats.materials.size() - 1;

            // per-frame palette SSBOs (host-visible, memcpy'd in classify)
            int frames = RenderingEngine.MAX_FRAMES_IN_FLIGHT;
            e.paletteBuffers = new VulkanBuffer[frames];
            e.paletteViews = new java.nio.FloatBuffer[frames];
            e.paletteAllocations = new long[frames];
            e.paletteSets = new ca.artemis.vulkan.api.descriptor.DescriptorSet[frames];
            int paletteFloats = actor.skeleton.boneCount * 16;
            PointerBuffer pps = MemoryUtil.memAllocPointer(frames);
            for (int f = 0; f < frames; f++) {
                e.paletteBuffers[f] = new VulkanBuffer.Builder()
                    .setLength(paletteFloats).setSize(4)
                    .setBufferUsage(VK11.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT)
                    .setMemoryIntent(MemoryIntent.HOST_VISIBLE)
                    .build(allocator);
                Vma.vmaMapMemory(allocator.getHandle(), e.paletteBuffers[f].getAllocationHandle(), pps);
                e.paletteViews[f] = pps.getFloatBuffer(0, paletteFloats);
                e.paletteAllocations[f] = e.paletteBuffers[f].getAllocationHandle();
            }
            MemoryUtil.memFree(pps);

            entities.add(e);
            loadHeadEntity(e);
            if (terrainHeight != null && !Boolean.getBoolean("artemis.noNpcs")) {
                loadWolfNpcs(pos);
            }
            System.out.println("[world] skinned entity: " + actor.skeleton.boneCount + " bones, "
                + actor.vertexCount + " verts, clip=" + (e.clip != null ? e.clip.duration + "s" : "none")
                + " at (" + pos[0] + "," + pos[1] + "," + pos[2] + ")");
        } catch (Exception ex) {
            System.out.println("[world] skinned entity load failed: " + ex);
            ex.printStackTrace();
        }
    }

    /**
     * P4 breadth milestone: a pack of wolves wandering near the hero spawn. Wolves share
     * their geometry streams (same actor) but own their instance/palette state; each runs
     * the shared character physics through NpcController. Count via -Dartemis.wolfCount.
     */
    private void loadWolfNpcs(float[] heroPos) {
        Path cxact = Path.of(ANIM_DIR, "G3_Wolf_Body_01.cxact");
        if (!Files.exists(cxact)) {
            System.out.println("[world] no cooked wolf actor - no npcs");
            return;
        }
        try {
            CookedActor actor = CookedActor.load(cxact);
            int count = Integer.parseInt(System.getProperty("artemis.wolfCount", "4"));

            // geometry streams shared by the whole pack (static data)
            VulkanBuffer vertexBuffer = new VulkanBuffer.Builder()
                .setLength(actor.vertexCount).setSize(48)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(vertexBuffer, toByteBuffer(actor.vertices));
            VulkanBuffer indexBuffer = new VulkanBuffer.Builder()
                .setLength(actor.indexCount).setSize(4)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(indexBuffer, toByteBuffer(actor.indices));
            VulkanBuffer boneBuffer = new VulkanBuffer.Builder()
                .setLength(actor.vertexCount).setSize(16)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(boneBuffer, toByteBuffer(actor.boneData));

            Material wolfMat = null;
            Path dds = Path.of(GpuWorld.COOKED_DIR, "textures", "G3_Monster_Wolf_Body_Diffuse_S1.dds");
            if (Files.exists(dds)) {
                wolfMat = textures.uploadTextureDds("__wolf__", dds);
            }
            if (wolfMat == null) {
                wolfMat = textures.uploadTextureData("__wolf__", 1, 1, ByteBuffer.wrap(new byte[]{(byte) 90, (byte) 90, (byte) 95, (byte) 255}));
            }
            mats.materials.add(wolfMat);
            int materialIndex = mats.materials.size() - 1;

            ca.artemis.engine.anim.AnimationClip idle = loadClip(actor, "Wolf_Stand_None_None_P0_Ambient_Loop_N_Fwd_00_%_05_P0_0.cxmot");
            ca.artemis.engine.anim.AnimationClip walk = loadClip(actor, "Wolf_Stand_None_Fist_P0_Move_Walk_N_Fwd_00_%_00_P0_150.cxmot");
            ca.artemis.engine.anim.AnimationClip run = loadClip(actor, "Wolf_Stand_None_Fist_P0_Move_Run_N_Fwd_00_%_00_P0_400.cxmot");

            // flat pocket probed with TerrainHeight.probeColumn: heights 64.7-68.2 over
            // 24x24m, no cliffs (the hero spawn area itself is a cliff shelf - wolves there
            // spend their time headbutting rock). Center override: -Dartemis.wolfPos=x,y
            String[] wp = System.getProperty("artemis.wolfPos", "26,182").split(",");
            float centerX = Float.parseFloat(wp[0]), centerY = Float.parseFloat(wp[1]);
            float[][] offsets = {{0f, 0f}, {-5f, 3f}, {4f, -4f}, {6f, 5f}, {-3f, -6f}, {2f, 7f}};
            int frames = RenderingEngine.MAX_FRAMES_IN_FLIGHT;
            int paletteFloats = actor.skeleton.boneCount * 16;
            for (int w = 0; w < Math.min(count, offsets.length); w++) {
                SkinnedEntity e = new SkinnedEntity(actor.skeleton.boneCount);
                e.actor = actor;
                e.indexCount = actor.indexCount;
                e.sampler = new PoseSampler(actor.skeleton);
                e.vertexBuffer = vertexBuffer;
                e.indexBuffer = indexBuffer;
                e.boneBuffer = boneBuffer;
                e.materialIndex = materialIndex;
                e.animController = new ca.artemis.game.anim.AnimController(idle, walk, run, null);
                e.clip = idle;

                float wx = centerX + offsets[w][0];
                float wy = centerY + offsets[w][1];
                float wz = 68f;
                e.npc = new NpcController(wx, wy, wz, e.animController, terrainHeight,
                    0.30f, 0.75f, 8f, 1.5f, 4.0f, 1234 + w * 977);
                e.npc.snapToGround();
                e.npc.yaw = (float) (w * 1.7);

                e.baseInstance = G3Transforms.instanceMatrix(null);
                e.instanceBuffer = new VulkanBuffer.Builder()
                    .setLength(16).setSize(4)
                    .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)
                    .setMemoryIntent(MemoryIntent.HOST_VISIBLE)
                    .build(allocator);
                PointerBuffer ip = MemoryUtil.memAllocPointer(1);
                Vma.vmaMapMemory(allocator.getHandle(), e.instanceBuffer.getAllocationHandle(), ip);
                e.instanceView = ip.getFloatBuffer(0, 16);
                MemoryUtil.memFree(ip);
                e.instanceScratch[12] = e.npc.posX; e.instanceScratch[13] = e.npc.posY; e.instanceScratch[14] = e.npc.posZ;
                System.arraycopy(e.baseInstance, 0, e.instanceScratch, 0, 12);
                e.instanceScratch[15] = 1f;
                e.instanceView.put(e.instanceScratch).flip();

                e.paletteBuffers = new VulkanBuffer[frames];
                e.paletteViews = new java.nio.FloatBuffer[frames];
                e.paletteAllocations = new long[frames];
                e.paletteSets = new ca.artemis.vulkan.api.descriptor.DescriptorSet[frames];
                PointerBuffer pps = MemoryUtil.memAllocPointer(frames);
                for (int f = 0; f < frames; f++) {
                    e.paletteBuffers[f] = new VulkanBuffer.Builder()
                        .setLength(paletteFloats).setSize(4)
                        .setBufferUsage(VK11.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT)
                        .setMemoryIntent(MemoryIntent.HOST_VISIBLE)
                        .build(allocator);
                    Vma.vmaMapMemory(allocator.getHandle(), e.paletteBuffers[f].getAllocationHandle(), pps);
                    e.paletteViews[f] = pps.getFloatBuffer(0, paletteFloats);
                    e.paletteAllocations[f] = e.paletteBuffers[f].getAllocationHandle();
                }
                MemoryUtil.memFree(pps);
                entities.add(e);
            }
            uploader.flushUploads();
            System.out.println("[world] wolf npcs: " + Math.min(count, offsets.length) + " at spawn, "
                + actor.skeleton.boneCount + " bones, idle=" + (idle != null) + " walk=" + (walk != null) + " run=" + (run != null));
        } catch (Exception ex) {
            System.out.println("[world] wolf npc load failed: " + ex);
            ex.printStackTrace();
        }
    }

    private static final String HEAD_TEXTURE = GpuWorld.ROOT + "/decompiled/actors/player/textures_src/G3_Animation_Head_Hero_01_S1.png";

    /**
     * Modular character parts: the hero head is a separate actor skinned to the same rig.
     * Rest poses and inverse binds of same-named bones are numerically identical (verified:
     * max inverse-bind diff 1.8e-4), so the head renders with the body's bone palette and
     * instance transform verbatim — only its bone-index space differs, remapped here by name.
     */
    private void loadHeadEntity(SkinnedEntity body) {
        Path cxact = Path.of(ANIM_DIR, "G3_Head_Hero_Hero_01.cxact");
        if (!Files.exists(cxact)) {
            System.out.println("[world] no cooked head actor - hero stays headless");
            return;
        }
        try {
            CookedActor actor = CookedActor.load(cxact);
            SkinnedEntity body0 = body;
            var headSkel = actor.skeleton;
            var bodySkel = body0.actor.skeleton;

            // remap bone stream indices: head skeleton -> body skeleton by bone name
            int[] remap = new int[headSkel.boneCount];
            boolean[] used = new boolean[headSkel.boneCount];
            byte[] bones = actor.boneData;
            for (int v = 0; v < actor.vertexCount; v++) {
                for (int k = 0; k < 8; k++) {
                    if ((bones[v * 16 + 8 + k] & 0xff) > 0) used[bones[v * 16 + k] & 0xff] = true;
                }
            }
            for (int i = 0; i < remap.length; i++) {
                remap[i] = bodySkel.boneIndex(headSkel.boneNames[i]);
                if (remap[i] < 0 && used[i]) {
                    System.out.println("[world] head bone missing in body skeleton: " + headSkel.boneNames[i]);
                    remap[i] = 0;
                }
            }
            for (int v = 0; v < actor.vertexCount; v++) {
                for (int k = 0; k < 8; k++) {
                    bones[v * 16 + k] = (byte) remap[bones[v * 16 + k] & 0xff];
                }
            }

            SkinnedEntity h = new SkinnedEntity(bodySkel.boneCount);
            h.actor = actor;
            h.indexCount = actor.indexCount;
            h.paletteSource = body0;

            h.vertexBuffer = new VulkanBuffer.Builder()
                .setLength(actor.vertexCount).setSize(48)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(h.vertexBuffer, toByteBuffer(actor.vertices));

            h.indexBuffer = new VulkanBuffer.Builder()
                .setLength(actor.indexCount).setSize(4)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(h.indexBuffer, toByteBuffer(actor.indices));

            h.boneBuffer = new VulkanBuffer.Builder()
                .setLength(actor.vertexCount).setSize(16)
                .setBufferUsage(VK11.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK11.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                .setMemoryIntent(MemoryIntent.DEVICE_LOCAL)
                .build(allocator);
            uploader.queueUpload(h.boneBuffer, toByteBuffer(bones));
            uploader.flushUploads(); // the body's flush already ran inside loadSkinnedEntities

            // shared pose: same instance transform and same palette SSBOs as the body
            h.instanceBuffer = body0.instanceBuffer;
            h.paletteBuffers = body0.paletteBuffers;
            h.paletteViews = body0.paletteViews;
            h.paletteAllocations = body0.paletteAllocations;
            h.paletteSets = new ca.artemis.vulkan.api.descriptor.DescriptorSet[RenderingEngine.MAX_FRAMES_IN_FLIGHT];

            Material headMat = Files.exists(Path.of(HEAD_TEXTURE))
                ? textures.uploadTexturePng("__hero_head__", Path.of(HEAD_TEXTURE))
                : null;
            if (headMat == null) {
                headMat = textures.uploadTextureData("__hero_head__", 1, 1, ByteBuffer.wrap(new byte[]{(byte) 200, (byte) 160, (byte) 130, (byte) 255}));
            }
            mats.materials.add(headMat);
            h.materialIndex = mats.materials.size() - 1;

            entities.add(h);
            System.out.println("[world] hero head: " + actor.vertexCount + " verts, shares body pose");
        } catch (Exception ex) {
            System.out.println("[world] head load failed: " + ex);
            ex.printStackTrace();
        }
    }

    /**
     * Closes every uniquely owned GPU buffer used by skinned entities.
     * <p>
     * Wolves share static geometry buffers, and modular parts such as the hero head share their body's instance and
     * palette buffers. Identity-based de-duplication therefore reflects ownership-independent object identity rather
     * than trying to infer sharing flags from each entity.
     */
    public void close() {
        java.util.IdentityHashMap<VulkanBuffer, Boolean> uniqueBuffers = new java.util.IdentityHashMap<>();
        java.util.HashSet<Long> mappedAllocations = new java.util.HashSet<>();
        for (SkinnedEntity entity : entities) {
            if (entity.vertexBuffer != null) uniqueBuffers.put(entity.vertexBuffer, Boolean.TRUE);
            if (entity.indexBuffer != null) uniqueBuffers.put(entity.indexBuffer, Boolean.TRUE);
            if (entity.boneBuffer != null) uniqueBuffers.put(entity.boneBuffer, Boolean.TRUE);
            if (entity.instanceBuffer != null) {
                uniqueBuffers.put(entity.instanceBuffer, Boolean.TRUE);
                mappedAllocations.add(entity.instanceBuffer.getAllocationHandle());
            }
            if (entity.paletteBuffers != null) {
                for (VulkanBuffer paletteBuffer : entity.paletteBuffers) {
                    if (paletteBuffer != null) {
                        uniqueBuffers.put(paletteBuffer, Boolean.TRUE);
                        mappedAllocations.add(paletteBuffer.getAllocationHandle());
                    }
                }
            }
        }
        for (VulkanBuffer buffer : uniqueBuffers.keySet()) {
            long allocation = buffer.getAllocationHandle();
            if (mappedAllocations.contains(allocation)) {
                org.lwjgl.util.vma.Vma.vmaUnmapMemory(allocator.getHandle(), allocation);
            }
            buffer.close();
        }
    }

    private static float[] parseHeroPos() {
        String p = System.getProperty("artemis.heroPos", "0,147,69");
        String[] t = p.split(",");
        return new float[]{Float.parseFloat(t[0]), Float.parseFloat(t[1]), Float.parseFloat(t[2])};
    }

    private static ca.artemis.engine.anim.AnimationClip loadClip(CookedActor actor, String name) {
        try {
            Path p = Path.of(ANIM_DIR, name);
            return Files.exists(p) ? CookedClip.load(p, actor.skeleton) : null;
        } catch (java.io.IOException ex) {
            System.out.println("[world] clip load failed: " + name + ": " + ex.getMessage());
            return null;
        }
    }

    /** Creates palette descriptor sets once the shader program exists (called lazily from record). */
    private void createDescriptorSets(ca.artemis.engine.render.entity.EntityShaderProgram program) {
        for (SkinnedEntity e : entities) {
            if (e.paletteSets[0] != null) continue;
            for (int f = 0; f < RenderingEngine.MAX_FRAMES_IN_FLIGHT; f++) {
                ca.artemis.vulkan.api.descriptor.DescriptorSet set =
                    new ca.artemis.vulkan.api.descriptor.DescriptorSet(device, program.getSkinnedPool(), program.getSkinnedLayout());
                set.updateDescriptorBuffer(e.paletteBuffers[f], (long) e.paletteBuffers[f].getLength() * e.paletteBuffers[f].getSize(), 0, 0, DescriptorType.STORAGE_BUFFER);
                e.paletteSets[f] = set;
            }
        }
    }

    /** Per-frame animation: advance clocks, sample poses, memcpy palettes into this frame's SSBOs. */
    /** Wired from MainScene when the player controls the hero. */
    public ca.artemis.engine.core.Keyboard heroKeyboard;
    public java.util.function.DoubleSupplier heroCamYaw;

    public void updateAnimation(int frameIndex) {
        if (entities.isEmpty()) return;
        long now = System.nanoTime();
        float dt = animLastNanos == 0 ? 0 : (now - animLastNanos) / 1e9f;
        animLastNanos = now;
        if (ANIM_FREEZE >= 0) dt = 0;
        for (SkinnedEntity e : entities) {
            if (e.paletteSource != null) continue; // pose shared with the source entity
            if (e.hero != null && e.animController != null) {
                if (ANIM_FREEZE >= 0) {
                    // reproducible captures: pin the idle pose, ignore input and controller
                    if (e.clip != null) {
                        e.sampler.evaluate(e.clip, Math.min(ANIM_FREEZE, e.clip.duration));
                    } else {
                        e.sampler.evaluateRest();
                    }
                } else {
                    if (heroKeyboard != null) {
                        float camYaw = heroCamYaw != null ? (float) heroCamYaw.getAsDouble() : 0f;
                        e.hero.update(dt, heroKeyboard, camYaw);
                        e.hero.writeInstanceMatrix(e.baseInstance, e.instanceScratch);
                        e.instanceView.rewind();
                        e.instanceView.put(e.instanceScratch);
                    }
                    e.animController.update(dt);
                    e.animController.blendOperands(e.blendClips, e.blendOps);
                    if (e.blendClips[1] != null) {
                        e.sampler.evaluateBlend(e.blendClips[0], e.blendOps[0], e.blendClips[1], e.blendOps[1], e.blendOps[2]);
                    } else if (e.blendClips[0] != null) {
                        e.sampler.evaluate(e.blendClips[0], e.blendOps[0]);
                    } else {
                        e.sampler.evaluateRest();
                    }
                }
            } else if (e.npc != null && e.animController != null) {
                if (ANIM_FREEZE >= 0) {
                    if (e.clip != null) {
                        e.sampler.evaluate(e.clip, Math.min(ANIM_FREEZE, e.clip.duration));
                    } else {
                        e.sampler.evaluateRest();
                    }
                } else {
                    e.npc.update(dt);   // advances the AnimController internally
                    e.npc.writeInstanceMatrix(e.baseInstance, e.instanceScratch);
                    e.instanceView.rewind();
                    e.instanceView.put(e.instanceScratch);
                    e.animController.blendOperands(e.blendClips, e.blendOps);
                    if (e.blendClips[1] != null) {
                        e.sampler.evaluateBlend(e.blendClips[0], e.blendOps[0], e.blendClips[1], e.blendOps[1], e.blendOps[2]);
                    } else if (e.blendClips[0] != null) {
                        e.sampler.evaluate(e.blendClips[0], e.blendOps[0]);
                    } else {
                        e.sampler.evaluateRest();
                    }
                }
            } else if (e.clip != null) {
                if (ANIM_FREEZE >= 0) {
                    e.animTime = ANIM_FREEZE;
                } else {
                    e.animTime += dt;
                    if (e.loop && e.animTime > e.clip.duration) e.animTime %= e.clip.duration;
                }
                e.sampler.evaluate(e.clip, Math.min(e.animTime, e.clip.duration));
            } else {
                e.sampler.evaluateRest();
            }
            if (Boolean.getBoolean("artemis.skinIdentity")) {
                for (int b = 0; b < e.actor.skeleton.boneCount; b++) {
                    for (int k = 0; k < 16; k++) e.paletteScratch[b * 16 + k] = (k % 5 == 0) ? 1f : 0f;
                }
            } else {
                e.sampler.writeSkinPalette(e.paletteScratch);
            }
            java.nio.FloatBuffer view = e.paletteViews[frameIndex];
            view.rewind();
            view.put(e.paletteScratch);
        }
    }

    /** Skinned characters: same material binding as static geometry (set 0) + bone palette SSBO (set 1). */
    public void recordSkinned(MemoryStack stack, SecondaryCommandBuffer cb, ShaderProgram shaderProgram,
                       DescriptorSet[] frameSets, int frameIndex, float time, RecordStats stats) {
        ca.artemis.engine.render.entity.EntityShaderProgram program =
            (ca.artemis.engine.render.entity.EntityShaderProgram) shaderProgram;
        GraphicsPipeline skinnedPipeline = program.getSkinnedPipeline();
        if (skinnedPipeline == null) return;
        createDescriptorSets(program);
        if (entities.get(0).paletteSets[frameIndex] == null) return;

        cb.bindPipelineCmd(VK11.VK_PIPELINE_BIND_POINT_GRAPHICS, skinnedPipeline);
        long layout = skinnedPipeline.getPipelineLayout();

        LongBuffer pBuffers = stack.callocLong(3);
        LongBuffer pOffsets = stack.callocLong(3);
        LongBuffer pSets = stack.callocLong(2);
        FloatBuffer pc = stack.callocFloat(4);
        pc.put(0, time).put(1, 0.0f).put(2, 0.0f).put(3, 0.0f);
        VK11.vkCmdPushConstants(cb.getCommandBuffer(), layout,
            VK11.VK_SHADER_STAGE_VERTEX_BIT | VK11.VK_SHADER_STAGE_FRAGMENT_BIT, 0, pc);
        VK11.vkCmdSetDepthBias(cb.getCommandBuffer(), 0.0f, 0.0f, 0.0f);

        for (SkinnedEntity e : entities) {
            if (e.paletteSets[frameIndex] == null) continue;
            if (!skinnedDebugLogged) {
                skinnedDebugLogged = true;
                System.out.println("[skinned] recording: tris=" + e.indexCount / 3
                    + " pal[0] t=(" + e.paletteScratch[12] + "," + e.paletteScratch[13] + "," + e.paletteScratch[14] + ")"
                    + " matSet=" + frameSets[e.materialIndex].getHandle());
            }
            pBuffers.put(0, e.vertexBuffer.getHandle());
            pBuffers.put(1, e.instanceBuffer.getHandle());
            pBuffers.put(2, e.boneBuffer.getHandle());
            pOffsets.put(0, 0L);
            pOffsets.put(1, 0L);
            pOffsets.put(2, 0L);
            VK11.vkCmdBindVertexBuffers(cb.getCommandBuffer(), 0, pBuffers, pOffsets);
            VK11.vkCmdBindIndexBuffer(cb.getCommandBuffer(), e.indexBuffer.getHandle(), 0, VK11.VK_INDEX_TYPE_UINT32);
            pSets.put(0, frameSets[e.materialIndex].getHandle());
            pSets.put(1, e.paletteSets[frameIndex].getHandle());
            VK11.vkCmdBindDescriptorSets(cb.getCommandBuffer(), VK11.VK_PIPELINE_BIND_POINT_GRAPHICS,
                layout, 0, pSets, null);
            VK11.vkCmdDrawIndexed(cb.getCommandBuffer(), e.indexCount, 1, 0, 0, 0);
            stats.draws++;
            stats.tris += e.indexCount / 3;
            stats.instances++;
        }
    }
}
