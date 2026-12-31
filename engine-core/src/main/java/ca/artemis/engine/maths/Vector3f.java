package ca.artemis.engine.maths;

/**
 * Mutable 3-component float vector.
 *
 * Mutation contract (uniform across the maths package): instance methods mutate
 * {@code this} and return it, so chained or looped use allocates nothing. The caller
 * owns object lifetime — reuse scratch instances in hot paths instead of allocating
 * per iteration. Read-only operations (dot/length/...) do not mutate.
 */
public class Vector3f {

    public static final int LENGTH = 3;
    public static final int BYTES = LENGTH * Float.BYTES;

    public float x;
    public float y;
    public float z;

    public Vector3f() {
    }

    public Vector3f(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public Vector3f(Vector3f v) {
        set(v);
    }

    /** Reads three consecutive floats starting at {@code offset}. */
    public Vector3f(float[] data, int offset) {
        set(data, offset);
    }

    public Vector3f set(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
        return this;
    }

    public Vector3f set(Vector3f v) {
        return set(v.x, v.y, v.z);
    }

    /** Reads three consecutive floats starting at {@code offset}. */
    public Vector3f set(float[] data, int offset) {
        return set(data[offset], data[offset + 1], data[offset + 2]);
    }

    /** Writes this vector into {@code out} at {@code offset} (three consecutive floats). */
    public void writeTo(float[] out, int offset) {
        out[offset] = x;
        out[offset + 1] = y;
        out[offset + 2] = z;
    }

    public Vector3f zero() {
        return set(0, 0, 0);
    }

    public Vector3f add(Vector3f v) {
        return set(x + v.x, y + v.y, z + v.z);
    }

    public Vector3f add(float x, float y, float z) {
        return set(this.x + x, this.y + y, this.z + z);
    }

    public Vector3f sub(Vector3f v) {
        return set(x - v.x, y - v.y, z - v.z);
    }

    public Vector3f scale(float s) {
        return set(x * s, y * s, z * s);
    }

    /** this += v * s — the fused accumulate used constantly in integration/animation code. */
    public Vector3f scaleAdd(Vector3f v, float s) {
        return set(x + v.x * s, y + v.y * s, z + v.z * s);
    }

    public Vector3f negate() {
        return set(-x, -y, -z);
    }

    public float dot(Vector3f v) {
        return x * v.x + y * v.y + z * v.z;
    }

    /** this = this x v. Safe when aliased (computed into locals first). */
    public Vector3f cross(Vector3f v) {
        float cx = y * v.z - z * v.y;
        float cy = z * v.x - x * v.z;
        float cz = x * v.y - y * v.x;
        return set(cx, cy, cz);
    }

    /** dest = a x b; dest may alias a or b. */
    public static Vector3f cross(Vector3f a, Vector3f b, Vector3f dest) {
        float cx = a.y * b.z - a.z * b.y;
        float cy = a.z * b.x - a.x * b.z;
        float cz = a.x * b.y - a.y * b.x;
        return dest.set(cx, cy, cz);
    }

    public float lengthSquared() {
        return x * x + y * y + z * z;
    }

    public float length() {
        return (float) Math.sqrt(lengthSquared());
    }

    public float distanceSquared(Vector3f v) {
        float dx = x - v.x, dy = y - v.y, dz = z - v.z;
        return dx * dx + dy * dy + dz * dz;
    }

    public float distance(Vector3f v) {
        return (float) Math.sqrt(distanceSquared(v));
    }

    /** Normalizes in place. Zero-length vectors are left unchanged. */
    public Vector3f normalize() {
        float len = length();
        if (len > 1e-8f) {
            scale(1.0f / len);
        }
        return this;
    }

    /** this = this + (target - this) * t */
    public Vector3f lerp(Vector3f target, float t) {
        return set(x + (target.x - x) * t, y + (target.y - y) * t, z + (target.z - z) * t);
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ", " + z + ")";
    }
}
