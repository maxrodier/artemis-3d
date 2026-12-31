package ca.artemis.engine.maths;

/**
 * Mutable 2-component float vector. Same mutation contract as {@link Vector3f}:
 * instance methods mutate {@code this} and return it; nothing allocates.
 */
public class Vector2f {

    public static final int LENGTH = 2;
    public static final int BYTES = LENGTH * Float.BYTES;

    public float x;
    public float y;

    public Vector2f() {
    }

    public Vector2f(float x, float y) {
        this.x = x;
        this.y = y;
    }

    public Vector2f(Vector2f v) {
        set(v);
    }

    /** Reads two consecutive floats starting at {@code offset}. */
    public Vector2f(float[] data, int offset) {
        set(data, offset);
    }

    public Vector2f set(float x, float y) {
        this.x = x;
        this.y = y;
        return this;
    }

    public Vector2f set(Vector2f v) {
        return set(v.x, v.y);
    }

    /** Reads two consecutive floats starting at {@code offset}. */
    public Vector2f set(float[] data, int offset) {
        return set(data[offset], data[offset + 1]);
    }

    /** Writes this vector into {@code out} at {@code offset} (two consecutive floats). */
    public void writeTo(float[] out, int offset) {
        out[offset] = x;
        out[offset + 1] = y;
    }

    public Vector2f zero() {
        return set(0, 0);
    }

    public Vector2f add(Vector2f v) {
        return set(x + v.x, y + v.y);
    }

    public Vector2f sub(Vector2f v) {
        return set(x - v.x, y - v.y);
    }

    public Vector2f scale(float s) {
        return set(x * s, y * s);
    }

    /** this += v * s */
    public Vector2f scaleAdd(Vector2f v, float s) {
        return set(x + v.x * s, y + v.y * s);
    }

    public Vector2f negate() {
        return set(-x, -y);
    }

    public float dot(Vector2f v) {
        return x * v.x + y * v.y;
    }

    public float lengthSquared() {
        return x * x + y * y;
    }

    public float length() {
        return (float) Math.sqrt(lengthSquared());
    }

    /** Normalizes in place. Zero-length vectors are left unchanged. */
    public Vector2f normalize() {
        float len = length();
        if (len > 1e-8f) {
            scale(1.0f / len);
        }
        return this;
    }

    /** this = this + (target - this) * t */
    public Vector2f lerp(Vector2f target, float t) {
        return set(x + (target.x - x) * t, y + (target.y - y) * t);
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ")";
    }
}
