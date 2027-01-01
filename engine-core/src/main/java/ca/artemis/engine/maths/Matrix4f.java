package ca.artemis.engine.maths;

/**
 * 4x4 matrix stored column-major in a raw float[16], in GLSL memory layout, so the
 * backing array can be uploaded directly into uniform/storage buffers without any
 * transpose or copy-out conversion. Projections use Vulkan conventions: [0,1] depth,
 * flipped Y; the view convention is world up = +Z.
 *
 * Two usage styles:
 *  - static factories (identity/mul/perspective/lookAt) returning raw float[16] arrays,
 *    for hot paths that feed arrays straight into GPU buffers;
 *  - the object wrapper with fluent init* methods, for convenient one-off construction.
 */
public class Matrix4f {

    public static final int LENGTH = 16;
    public static final int BYTES = LENGTH * Float.BYTES;

    /** Column-major storage: m[col * 4 + row]. */
    private final float[] m = new float[16];

    // ------------------------------------------------------------------
    // Static array helpers
    // ------------------------------------------------------------------

    public static float[] identity() {
        return new float[] {
            1,0,0,0,
            0,1,0,0,
            0,0,1,0,
            0,0,0,1
        };
    }

    /** C = A * B (column-major). */
    public static float[] mul(float[] a, float[] b) {
        float[] r = new float[16];
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                float s = 0;
                for (int k = 0; k < 4; k++) {
                    s += a[k * 4 + row] * b[col * 4 + k];
                }
                r[col * 4 + row] = s;
            }
        }
        return r;
    }

    /** Perspective projection for Vulkan: [0,1] depth, Y flipped. */
    public static float[] perspective(float fovyRad, float aspect, float zNear, float zFar) {
        float f = 1.0f / (float) Math.tan(fovyRad / 2.0);
        float[] m = new float[16];
        m[0]  = f / aspect;
        m[5]  = -f; // Y flip for Vulkan NDC
        m[10] = zFar / (zNear - zFar);
        m[11] = -1.0f;
        m[14] = zNear * zFar / (zNear - zFar);
        return m;
    }

    /**
     * Infinite reversed-Z perspective projection for Vulkan: near maps to depth 1,
     * infinity maps to depth 0, Y flipped. The CPU-side far culling distance remains
     * a separate visibility decision; this projection itself has no far clip plane.
     */
    public static float[] reversedPerspectiveInfinite(float fovyRad, float aspect, float zNear) {
        float f = 1.0f / (float) Math.tan(fovyRad / 2.0);
        float[] m = new float[16];
        m[0]  = f / aspect;
        m[5]  = -f; // Y flip for Vulkan NDC
        m[10] = 0.0f;
        m[11] = -1.0f;
        m[14] = zNear;
        return m;
    }

    /** View matrix: camera at eye looking toward center, world up = +Z. */
    public static float[] lookAt(float ex, float ey, float ez, float cx, float cy, float cz) {
        // zAxis = normalize(eye - center)  (camera backward)
        float zx = ex - cx, zy = ey - cy, zz = ez - cz;
        float len = (float) Math.sqrt(zx*zx + zy*zy + zz*zz);
        zx /= len; zy /= len; zz /= len;
        // xAxis = normalize(cross(up, zAxis)), up = (0,0,1)
        float xx = -zy, xy = zx, xz = 0.0f;
        len = (float) Math.sqrt(xx*xx + xy*xy + xz*xz);
        if (len < 1e-6f) { xx = 1; xy = 0; xz = 0; } else { xx /= len; xy /= len; xz /= len; }
        // yAxis = cross(zAxis, xAxis)
        float yx = zy*xz - zz*xy;
        float yy = zz*xx - zx*xz;
        float yz = zx*xy - zy*xx;

        float[] m = new float[16];
        // columns: xAxis, yAxis, zAxis, translation = -R^T * eye
        m[0]  = xx; m[1]  = yx; m[2]  = zx; m[3]  = 0;
        m[4]  = xy; m[5]  = yy; m[6]  = zy; m[7]  = 0;
        m[8]  = xz; m[9]  = yz; m[10] = zz; m[11] = 0;
        m[12] = -(xx*ex + xy*ey + xz*ez);
        m[13] = -(yx*ex + yy*ey + yz*ez);
        m[14] = -(zx*ex + zy*ey + zz*ez);
        m[15] = 1;
        return m;
    }

    // ------------------------------------------------------------------
    // Object wrapper
    // ------------------------------------------------------------------

    /** Copy of the backing array in GPU-uploadable column-major order. */
    public float[] toArray() {
        float[] res = new float[16];
        System.arraycopy(m, 0, res, 0, 16);
        return res;
    }

    /** row i, col j. */
    public void set(int i, int j, float value) {
        m[j * 4 + i] = value;
    }

    /** row i, col j. */
    public float get(int i, int j) {
        return m[j * 4 + i];
    }

    public Matrix4f initIdentity() {
        System.arraycopy(identity(), 0, m, 0, 16);
        return this;
    }

    public Matrix4f initTranslation(float x, float y, float z) {
        initIdentity();
        m[12] = x; m[13] = y; m[14] = z;
        return this;
    }

    public Matrix4f initScaling(float x, float y, float z) {
        initIdentity();
        m[0] = x; m[5] = y; m[10] = z;
        return this;
    }

    /** Euler rotation in degrees, applied as Rz * Ry * Rx. */
    public Matrix4f initRotation(float x, float y, float z) {
        x = (float) Math.toRadians(x);
        y = (float) Math.toRadians(y);
        z = (float) Math.toRadians(z);

        float cx = (float) Math.cos(x), sx = (float) Math.sin(x);
        float cy = (float) Math.cos(y), sy = (float) Math.sin(y);
        float cz = (float) Math.cos(z), sz = (float) Math.sin(z);

        // column-major rotation matrices; columns are the rotated basis vectors
        float[] rx = {
            1, 0,   0,  0,
            0, cx,  sx, 0,
            0, -sx, cx, 0,
            0, 0,   0,  1
        };
        float[] ry = {
            cy,  0, -sy, 0,
            0,   1, 0,   0,
            sy,  0, cy,  0,
            0,   0, 0,   1
        };
        float[] rz = {
            cz,  sz, 0, 0,
            -sz, cz, 0, 0,
            0,   0,  1, 0,
            0,   0,  0, 1
        };

        float[] r = mul(rz, mul(ry, rx));
        System.arraycopy(r, 0, m, 0, 16);
        return this;
    }

    /**
     * Rotation matrix whose rows are the basis vectors (r, u, f) — the standard
     * quaternion rotation-matrix form produced by {@link Quaternion#toRotationMatrix()}.
     */
    public Matrix4f initRotation(Vector3f f, Vector3f u, Vector3f r) {
        initIdentity();
        // column-major storage of a matrix whose rows are r, u, f:
        // column j of storage holds row-entries r[j], u[j], f[j]
        m[0]  = r.x; m[1]  = u.x; m[2]  = f.x;
        m[4]  = r.y; m[5]  = u.y; m[6]  = f.y;
        m[8]  = r.z; m[9]  = u.z; m[10] = f.z;
        return this;
    }

    /** Perspective projection for Vulkan: [0,1] depth, Y flipped. fov in radians. */
    public Matrix4f initPerspective(float fov, float aspectRatio, float zNear, float zFar) {
        System.arraycopy(perspective(fov, aspectRatio, zNear, zFar), 0, m, 0, 16);
        return this;
    }

    /** Infinite reversed-Z perspective projection. fov in radians. */
    public Matrix4f initReversedPerspectiveInfinite(float fov, float aspectRatio, float zNear) {
        System.arraycopy(reversedPerspectiveInfinite(fov, aspectRatio, zNear), 0, m, 0, 16);
        return this;
    }

    /** Orthographic projection for Vulkan: [0,1] depth, Y flipped. */
    public Matrix4f initOrthographic(float left, float right, float bottom, float top, float near, float far) {
        float width = right - left;
        float height = top - bottom;
        float depth = far - near;

        for (int i = 0; i < 16; i++) m[i] = 0;
        m[0]  = 2f / width;
        m[5]  = -2f / height; // Y flip for Vulkan NDC
        m[10] = 1f / depth;
        m[12] = -(right + left) / width;
        m[13] = (top + bottom) / height;
        m[14] = -near / depth;
        m[15] = 1;
        return this;
    }

    /** Returns a new matrix: this * r (column-major). */
    public Matrix4f mul(Matrix4f r) {
        Matrix4f res = new Matrix4f();
        float[] out = mul(m, r.m);
        System.arraycopy(out, 0, res.m, 0, 16);
        return res;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                sb.append("[").append(get(i, j)).append("] ");
            }
            sb.append("\n");
        }
        return sb.toString();
    }
}
