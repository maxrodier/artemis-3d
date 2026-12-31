package ca.artemis.game.physics;

/** Static-world collision source. Gameplay code only talks to this interface. */
public interface CollisionWorld {

    /** Replace the soup contents with all solid triangles overlapping the world-space box. */
    void gather(float minX, float minY, float minZ, float maxX, float maxY, float maxZ, TriangleSoup out);
}
