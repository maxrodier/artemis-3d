package ca.artemis.game.world.speedtree;

/** Exact Adanos/SpeedTreeRT random stream and frame math recovered from the Adanos binary. */
final class SptExact {

    static final class Random {
        private static final int MODULUS = 2147483647;
        private int state;
        private final float[] table = new float[128];

        Random(int seed) {
            state = Math.max(1, seed);
            for (int i = 0; i < table.length; i++) {
                state = step(state);
                table[i] = state * (1f / MODULUS);
            }
        }

        private Random(int state, float[] table) {
            this.state = state;
            System.arraycopy(table, 0, this.table, 0, table.length);
        }

        private static int step(int value) {
            return (int) ((value * 16807L) % MODULUS);
        }

        Random copy() {
            return new Random(state, table);
        }

        void copyFrom(Random other) {
            state = other.state;
            System.arraycopy(other.table, 0, table, 0, table.length);
        }

        /** Bays-Durham shuffle exactly as implemented by Adanos. */
        float next() {
            state = step(state);
            int index = (int) ((double) (state * (1f / MODULUS)) * 128.0);
            float out = table[index];
            state = step(state);
            table[index] = state * (1f / MODULUS);
            return out;
        }
    }

    /** Column-major 3x3 matrix in the same memory order as Adanos. */
    static final class Mat3 {
        final float[] m = new float[9];

        static Mat3 identity() {
            Mat3 out = new Mat3();
            out.m[0] = out.m[4] = out.m[8] = 1;
            return out;
        }

        Mat3 copy() {
            Mat3 out = new Mat3();
            System.arraycopy(m, 0, out.m, 0, 9);
            return out;
        }

        private int i(int row, int col) { return col * 3 + row; }

        float get(int row, int col) { return m[i(row, col)]; }

        void set(int row, int col, float value) { m[i(row, col)] = value; }

        /** composeSptMatrices: out = a*b column-major. The binary accumulates the
         *  three products in reverse index order with a trailing +0.0f:
         *  ((A(r,2)B(2,c) + A(r,1)B(1,c)) + A(r,0)B(0,c)) + 0.0 — reproduced bit-exactly. */
        static Mat3 multiply(Mat3 a, Mat3 b) {
            Mat3 out = new Mat3();
            for (int r = 0; r < 3; r++) {
                for (int c = 0; c < 3; c++) {
                    out.m[out.i(r, c)] = a.get(r, 2) * b.get(2, c)
                            + a.get(r, 1) * b.get(1, c)
                            + a.get(r, 0) * b.get(0, c) + 0.0f;
                }
            }
            return out;
        }

        /** transformSptVector: transpose=false is M*v, transpose=true M^T*v.
         *  Accumulation order per the binary: (m2*v2 + m1*v1) + (m0*v0 + 0.0f). */
        float[] transform(float[] v, boolean transpose) {
            float[] out = new float[3];
            for (int r = 0; r < 3; r++) {
                if (transpose) {
                    out[r] = (m[r * 3 + 2] * v[2] + m[r * 3 + 1] * v[1]) + (m[r * 3] * v[0] + 0.0f);
                } else {
                    out[r] = (m[2 * 3 + r] * v[2] + m[1 * 3 + r] * v[1]) + (m[r] * v[0] + 0.0f);
                }
            }
            return out;
        }

        /** sptAxisRotation: degrees are divided by the float constant 57.29578,
         *  sin/cos evaluated in double, quantized to float, then every element
         *  computed in double precision and stored as float. Element order and
         *  product grouping mirror the decompilation exactly. */
        static Mat3 axisRotation(float degrees, float[] axis) {
            float radians = degrees / 57.295780181884766f;
            float s = (float) Math.sin((double) radians);
            float c = (float) Math.cos((double) radians);
            double ds = (double) s, dc = (double) c;
            double dt = (double) (1.0f - c);
            double x = (double) axis[0], y = (double) axis[1], z = (double) axis[2];
            double tx = dt * x;
            double tyz = dt * y * z;
            Mat3 out = new Mat3();
            out.m[0] = (float) (tx * x + dc);
            out.m[1] = (float) (ds * z + tx * y);
            out.m[2] = (float) (tx * z - ds * y);
            out.m[3] = (float) (tx * y - ds * z);
            out.m[4] = (float) (y * y * dt + dc);
            out.m[5] = (float) (x * ds + tyz);
            out.m[6] = (float) (ds * y + z * tx);
            out.m[7] = (float) (x * (-ds) + tyz);
            out.m[8] = (float) (z * z * dt + dc);
            return out;
        }

        /** Adanos rotateSptFrame: angles divided by the float 57.29578, sin/cos in
         *  double quantized to float, compose frame*euler post-multiply. */
        Mat3 rotateFrame(float aDegrees, float bDegrees) {
            float ra = aDegrees / 57.295780181884766f;
            float rb = bDegrees / 57.295780181884766f;
            float ca = (float) Math.cos((double) ra), sa = (float) Math.sin((double) ra);
            float cb = (float) Math.cos((double) rb), sb = (float) Math.sin((double) rb);
            Mat3 r = new Mat3();
            r.m[0] = ca * cb; r.m[1] = ca * sb; r.m[2] = -sa;
            r.m[3] = -sb;     r.m[4] = cb;      r.m[5] = 0;
            r.m[6] = cb * sa; r.m[7] = sa * sb; r.m[8] = ca;
            return multiply(this, r);
        }
    }

    /** sptDirectionCorrection: axis and verticality-scaled angle used for gravity.
     *  Bit-faithful arithmetic: -z sign-flipped bit-wise, reciprocal-then-multiply
     *  normalization, acos in double then float multiply by 57.29578, scale as
     *  double multiply-add (float)|90-angle| * -0.011111111380159855 + 1.0. */
    static final class Correction {
        final float[] axis;
        final float angle;
        final float scale;

        Correction(float[] direction) {
            float x = direction[0], y = direction[1], z = direction[2];
            float negY = Float.intBitsToFloat(Float.floatToRawIntBits(y) ^ 0x80000000);
            float negZ = Float.intBitsToFloat(Float.floatToRawIntBits(z) ^ 0x80000000);
            float inner = 1.0f;
            if (negZ <= 1.0f) inner = negZ;
            float acosInput = 1.0f < z ? -1.0f : inner;
            angle = (float) Math.acos((double) acosInput) * 57.295780181884766f;
            float length = (float) Math.sqrt(negY * negY + x * x);
            float recip = 1.0f / length;
            axis = new float[] {negY * recip, x * recip, recip * 0.0f};
            float diff = Float.intBitsToFloat(Float.floatToRawIntBits(90.0f - angle) & 0x7fffffff);
            scale = (float) ((double) diff * Double.longBitsToDouble(0xbf86c16c20000000L) + 1.0);
        }
    }

    /** evaluateSptCurve exact combination: the variance term comes FIRST —
     *  (((h2-(-h2))*draw + (-h2)) + (h1-h0)*value) + h0, single left-to-right float chain. */
    static float curve(SptCurve curve, float x, float random) {
        if (curve == null) return 0;
        float h0 = curve.header[0], h1 = curve.header[1], h2 = curve.header[2];
        float negH2 = Float.intBitsToFloat(Float.floatToRawIntBits(h2) ^ 0x80000000);
        return (h2 - negH2) * random + negH2 + (h1 - h0) * curve.evaluate(x) + h0;
    }

    /** evaluateSptCurveVariation: nearest table sample s; variance v.
     *  pos = v*s in float; neg = (float)((double)s * (double)-v) in double;
     *  result = draw * (pos - neg) + neg. Not algebraically symmetric in float. */
    static float variation(SptCurve curve, float x, float random) {
        if (curve == null) return 0;
        float v = curve.header[2];
        float s = curve.evaluateNearest(x);
        double negV = -((double) v);
        float neg = (float) ((double) s * negV);
        float pos = v * s;
        return random * (pos - neg) + neg;
    }
}
