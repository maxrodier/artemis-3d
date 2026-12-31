package ca.artemis.game.world.speedtree;

/** Minimal vector/quaternion math for tree generation. Self-contained on purpose. */
final class SptMath {

    static final class Vec3 {
        final float x, y, z;

        Vec3(float x, float y, float z) { this.x = x; this.y = y; this.z = z; }

        static final Vec3 ZERO = new Vec3(0, 0, 0);
        static final Vec3 X = new Vec3(1, 0, 0);
        static final Vec3 Y = new Vec3(0, 1, 0);

        Vec3 add(Vec3 o) { return new Vec3(x + o.x, y + o.y, z + o.z); }
        Vec3 sub(Vec3 o) { return new Vec3(x - o.x, y - o.y, z - o.z); }
        Vec3 mul(float s) { return new Vec3(x * s, y * s, z * s); }
        float dot(Vec3 o) { return x * o.x + y * o.y + z * o.z; }
        Vec3 cross(Vec3 o) {
            return new Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x);
        }
        float lengthSquared() { return x * x + y * y + z * z; }
        float length() { return (float) Math.sqrt(lengthSquared()); }

        Vec3 normalizeOr(Vec3 fallback) {
            float len = length();
            return len > 1e-9f ? mul(1f / len) : fallback;
        }

        Vec3 normalizeOrZero() {
            float len = length();
            return len > 1e-9f ? mul(1f / len) : ZERO;
        }

        Vec3 lerp(Vec3 o, float t) {
            return new Vec3(x + (o.x - x) * t, y + (o.y - y) * t, z + (o.z - z) * t);
        }

        float angleBetween(Vec3 o) {
            float d = normalizeOr(ZERO).dot(o.normalizeOr(ZERO));
            return (float) Math.acos(Math.max(-1, Math.min(1, d)));
        }

        /** Any unit vector perpendicular to this one. */
        Vec3 anyOrthonormal() {
            Vec3 a = Math.abs(x) < 0.9f ? X : Y;
            return cross(a).normalizeOr(Y);
        }

        boolean isFinite() { return Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z); }
        float[] array() { return new float[]{x, y, z}; }
    }

    /** Axis-angle quaternion, minimal surface. */
    static final class Quat {
        private final float w, x, y, z;

        private Quat(float w, float x, float y, float z) { this.w = w; this.x = x; this.y = y; this.z = z; }

        static Quat fromAxisAngle(Vec3 axis, float angle) {
            float half = angle * 0.5f;
            float s = (float) Math.sin(half);
            return new Quat((float) Math.cos(half), axis.x * s, axis.y * s, axis.z * s);
        }

        /** Rotate a vector by this quaternion: t = 2*cross(q.xyz, v); v' = v + w*t + cross(q.xyz, t). */
        Vec3 rotate(Vec3 v) {
            Vec3 qv = new Vec3(x, y, z);
            Vec3 t = qv.cross(v).mul(2f);
            return v.add(t.mul(w)).add(qv.cross(t));
        }
    }
}
