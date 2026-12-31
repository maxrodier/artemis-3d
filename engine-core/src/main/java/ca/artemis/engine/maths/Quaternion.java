package ca.artemis.engine.maths;

/**
 * Mutable quaternion for rotations, with the operations skeletal animation actually
 * needs: composition, vector rotation, slerp/nlerp interpolation and conversion to/from
 * column-major rotation matrices.
 *
 * Conventions (must match {@link Matrix4f}):
 *  - column-vector convention: composition {@code a.mul(b)} yields the rotation that
 *    applies {@code b} first, then {@code a} — exactly like matrix multiplication
 *    {@code M(a) * M(b)} in column-major layout;
 *  - matrix conversion uses the same column-major float[16] layout as Matrix4f, so
 *    results can be written directly into GPU-uploadable arrays (e.g. a bone palette).
 *
 * Mutation contract: instance methods mutate {@code this} and return it; hot paths
 * (slerp/rotate/matrix-write) allocate nothing. Quaternions are internally normalized
 * where required; inputs produced by interpolation or repeated composition should be
 * renormalized occasionally to fight float drift.
 */
public class Quaternion {

    public float x;
    public float y;
    public float z;
    public float w;

    public Quaternion() {
        setIdentity();
    }

    public Quaternion(float x, float y, float z, float w) {
        set(x, y, z, w);
    }

    public Quaternion(Quaternion q) {
        set(q);
    }

    /** Rotation of {@code angle} radians around the (not necessarily normalized) axis. */
    public Quaternion(Vector3f axis, float angle) {
        setFromAxisAngle(axis, angle);
    }

    public static Quaternion identity() {
        return new Quaternion(0, 0, 0, 1);
    }

    public Quaternion set(float x, float y, float z, float w) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.w = w;
        return this;
    }

    public Quaternion set(Quaternion q) {
        return set(q.x, q.y, q.z, q.w);
    }

    public Quaternion setIdentity() {
        return set(0, 0, 0, 1);
    }

    /** Rotation of {@code angle} radians around {@code axis} (the axis is normalized internally). */
    public Quaternion setFromAxisAngle(Vector3f axis, float angle) {
        float len = axis.length();
        if (len < 1e-8f) {
            return setIdentity();
        }
        float inv = 1.0f / len;
        float sinHalf = (float) Math.sin(angle / 2);
        return set(axis.x * inv * sinHalf, axis.y * inv * sinHalf, axis.z * inv * sinHalf, (float) Math.cos(angle / 2));
    }

    public float lengthSquared() {
        return x * x + y * y + z * z + w * w;
    }

    public float length() {
        return (float) Math.sqrt(lengthSquared());
    }

    public Quaternion normalize() {
        float len = length();
        if (len > 1e-8f) {
            float inv = 1.0f / len;
            set(x * inv, y * inv, z * inv, w * inv);
        }
        return this;
    }

    /** this = this * q — the rotation that applies {@code q} first, then {@code this}. Alias-safe. */
    public Quaternion mul(Quaternion q) {
        float nx = w * q.x + x * q.w + y * q.z - z * q.y;
        float ny = w * q.y - x * q.z + y * q.w + z * q.x;
        float nz = w * q.z + x * q.y - y * q.x + z * q.w;
        float nw = w * q.w - x * q.x - y * q.y - z * q.z;
        return set(nx, ny, nz, nw);
    }

    /** dest = a * b; dest may alias a or b. */
    public static Quaternion mul(Quaternion a, Quaternion b, Quaternion dest) {
        float nx = a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y;
        float ny = a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x;
        float nz = a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w;
        float nw = a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z;
        return dest.set(nx, ny, nz, nw);
    }

    /** this = conjugate(this). For unit quaternions the conjugate is the inverse rotation. */
    public Quaternion conjugate() {
        return set(-x, -y, -z, w);
    }

    /** this = inverse(this) = conjugate / norm². */
    public Quaternion invert() {
        float normSq = lengthSquared();
        if (normSq < 1e-12f) {
            return setIdentity();
        }
        float inv = 1.0f / normSq;
        return set(-x * inv, -y * inv, -z * inv, w * inv);
    }

    public float dot(Quaternion q) {
        return x * q.x + y * q.y + z * q.z + w * q.w;
    }

    /** Rotates {@code v} by this quaternion in place. Assumes the quaternion is normalized. */
    public Vector3f rotate(Vector3f v) {
        // t = 2 * cross(qvec, v); v' = v + w*t + cross(qvec, t)
        float tx = 2.0f * (y * v.z - z * v.y);
        float ty = 2.0f * (z * v.x - x * v.z);
        float tz = 2.0f * (x * v.y - y * v.x);
        float rx = v.x + w * tx + (y * tz - z * ty);
        float ry = v.y + w * ty + (z * tx - x * tz);
        float rz = v.z + w * tz + (x * ty - y * tx);
        return v.set(rx, ry, rz);
    }

    /**
     * Spherical interpolation toward {@code target}; {@code t} in [0,1]. Takes the short
     * path (flips sign when the quaternions lie in opposite hemispheres, since q and -q
     * are the same rotation). Allocates nothing; result ends in {@code this}.
     */
    public Quaternion slerp(Quaternion target, float t) {
        float tx = target.x, ty = target.y, tz = target.z, tw = target.w;
        float cosHalfTheta = x * tx + y * ty + z * tz + w * tw;
        if (cosHalfTheta < 0) {
            cosHalfTheta = -cosHalfTheta;
            tx = -tx; ty = -ty; tz = -tz; tw = -tw;
        }
        if (cosHalfTheta > 0.9995f) {
            // nearly parallel: linear blend + normalize is indistinguishable
            return set(x + (tx - x) * t, y + (ty - y) * t, z + (tz - z) * t, w + (tw - w) * t).normalize();
        }
        float halfTheta = (float) Math.acos(cosHalfTheta);
        float sinHalfTheta = (float) Math.sqrt(1.0f - cosHalfTheta * cosHalfTheta);
        float a = (float) Math.sin((1 - t) * halfTheta) / sinHalfTheta;
        float b = (float) Math.sin(t * halfTheta) / sinHalfTheta;
        return set(x * a + tx * b, y * a + ty * b, z * a + tz * b, w * a + tw * b);
    }

    /**
     * Normalized linear interpolation toward {@code target}. Cheaper than slerp and
     * visually equivalent for small angular deltas (the common keyframe case); use
     * slerp when constant angular velocity over large angles matters.
     */
    public Quaternion nlerp(Quaternion target, float t) {
        float tx = target.x, ty = target.y, tz = target.z, tw = target.w;
        float cosHalfTheta = x * tx + y * ty + z * tz + w * tw;
        if (cosHalfTheta < 0) {
            tx = -tx; ty = -ty; tz = -tz; tw = -tw;
        }
        return set(x + (tx - x) * t, y + (ty - y) * t, z + (tz - z) * t, w + (tw - w) * t).normalize();
    }

    /**
     * Writes the rotation matrix into {@code out} at {@code offset} as 16 floats in the
     * column-major {@link Matrix4f} layout (zero translation). This is the bone-palette
     * hot path: one quaternion can be written straight into its palette slot.
     * Assumes a normalized quaternion.
     */
    public void writeRotationMatrix(float[] out, int offset) {
        float xx = x * x, yy = y * y, zz = z * z;
        float xy = x * y, xz = x * z, yz = y * z;
        float wx = w * x, wy = w * y, wz = w * z;

        // column-major: out[col * 4 + row]
        out[offset]      = 1 - 2 * (yy + zz);
        out[offset + 1]  = 2 * (xy + wz);
        out[offset + 2]  = 2 * (xz - wy);
        out[offset + 3]  = 0;
        out[offset + 4]  = 2 * (xy - wz);
        out[offset + 5]  = 1 - 2 * (xx + zz);
        out[offset + 6]  = 2 * (yz + wx);
        out[offset + 7]  = 0;
        out[offset + 8]  = 2 * (xz + wy);
        out[offset + 9]  = 2 * (yz - wx);
        out[offset + 10] = 1 - 2 * (xx + yy);
        out[offset + 11] = 0;
        out[offset + 12] = 0;
        out[offset + 13] = 0;
        out[offset + 14] = 0;
        out[offset + 15] = 1;
    }

    /** The rotation as a new column-major float[16]. */
    public float[] toRotationMatrixArray() {
        float[] out = new float[16];
        writeRotationMatrix(out, 0);
        return out;
    }

    /** The rotation as a Matrix4f object. */
    public Matrix4f toRotationMatrix() {
        Matrix4f result = new Matrix4f();
        float[] arr = toRotationMatrixArray();
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                result.set(row, col, arr[col * 4 + row]);
            }
        }
        return result;
    }

    /**
     * Sets this quaternion from the rotation part of a column-major matrix as written
     * by {@link #writeRotationMatrix} (translation ignored). Trace-based extraction.
     */
    public Quaternion setFromRotationMatrix(float[] m, int offset) {
        // columns of storage are the rotated basis vectors; m[col*4+row]
        float m00 = m[offset],      m10 = m[offset + 1],  m20 = m[offset + 2];
        float m01 = m[offset + 4],  m11 = m[offset + 5],  m21 = m[offset + 6];
        float m02 = m[offset + 8],  m12 = m[offset + 9],  m22 = m[offset + 10];

        float trace = m00 + m11 + m22;
        if (trace > 0) {
            float s = (float) Math.sqrt(trace + 1.0f) * 2;
            w = 0.25f * s;
            x = (m21 - m12) / s;
            y = (m02 - m20) / s;
            z = (m10 - m01) / s;
        } else if (m00 > m11 && m00 > m22) {
            float s = (float) Math.sqrt(1.0f + m00 - m11 - m22) * 2;
            w = (m21 - m12) / s;
            x = 0.25f * s;
            y = (m01 + m10) / s;
            z = (m02 + m20) / s;
        } else if (m11 > m22) {
            float s = (float) Math.sqrt(1.0f + m11 - m00 - m22) * 2;
            w = (m02 - m20) / s;
            x = (m01 + m10) / s;
            y = 0.25f * s;
            z = (m12 + m21) / s;
        } else {
            float s = (float) Math.sqrt(1.0f + m22 - m00 - m11) * 2;
            w = (m10 - m01) / s;
            x = (m02 + m20) / s;
            y = (m12 + m21) / s;
            z = 0.25f * s;
        }
        return normalize();
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ", " + z + ", " + w + ")";
    }
}
