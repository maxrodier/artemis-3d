package ca.artemis.game.physics;

/** Kinematic capsule state. Position is the feet center; z is up. */
public final class CharacterBody {
    public float x, y, z;
    public float vz;
    public boolean grounded;
    public float groundNx, groundNy, groundNz = 1f;
    /** Set by the last step: horizontal motion was stopped by a wall (non-walkable surface). */
    public boolean blocked;
    public float wallNx, wallNy;

    public void set(float x, float y, float z) {
        this.x = x; this.y = y; this.z = z;
    }
}
