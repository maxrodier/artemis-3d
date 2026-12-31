package ca.artemis.game.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared material tables for the world: the index-ordered texture list (the engine's
 * per-frame descriptor arrays key off these indices), the name -> index lookup used
 * when resolving mesh material ranges, and the water index the record path treats
 * specially (depth bias, wave displacement, blend-pass placement).
 */
public class WorldMaterials {
    public final List<Material> materials = new ArrayList<>();
    public final Map<String, Integer> materialIndex = new HashMap<>();
    public int waterMaterialIndex = -1;
    /** Fully alpha-tested-out material for helper meshes the original never draws (river depth volumes). */
    public int invisibleMaterialIndex = -1;
    /** Textures uploaded outside the world material set (sky panoramas etc), freed in close(). */
    public final List<Material> extraTextures = new ArrayList<>();

    public int add(Material m) {
        materials.add(m);
        return materials.size() - 1;
    }
}
