package ca.artemis.game.world;

import java.nio.FloatBuffer;

import ca.artemis.engine.anim.AnimationClip;
import ca.artemis.engine.anim.PoseSampler;
import ca.artemis.engine.vulkan.api.memory.VulkanBuffer;
import ca.artemis.game.anim.CookedActor;

/** A skinned character: cooked actor GPU streams + per-frame bone palette SSBO + CPU pose state. */
public class SkinnedEntity {
    public CookedActor actor;
    public VulkanBuffer vertexBuffer, indexBuffer, boneBuffer, instanceBuffer;
    public VulkanBuffer[] paletteBuffers;
    public java.nio.FloatBuffer[] paletteViews;
    public long[] paletteAllocations;
    public ca.artemis.engine.vulkan.api.descriptor.DescriptorSet[] paletteSets;
    public int indexCount;
    public int materialIndex;
    public PoseSampler sampler;
    public AnimationClip clip;
    public float animTime;
    public final float[] paletteScratch;
    public boolean loop = true;
    public ca.artemis.game.anim.AnimController animController;
    public HeroController hero;
    public NpcController npc;
    public float[] baseInstance;
    /** When set, this entity shares that entity's pose: same palette SSBOs and same
     *  instance buffer (modular character parts, e.g. head on a body). Bone indices in
     *  this entity's bone stream must already be remapped into the source's skeleton. */
    public SkinnedEntity paletteSource;
    public final float[] instanceScratch = new float[16];
    public final ca.artemis.engine.anim.AnimationClip[] blendClips = new ca.artemis.engine.anim.AnimationClip[2];
    public final float[] blendOps = new float[3];
    public java.nio.FloatBuffer instanceView;

    public SkinnedEntity(int boneCount) {
        paletteScratch = new float[boneCount * 16];
    }
}

