package ca.artemis.game.world.speedtree;

import java.util.ArrayList;
import java.util.List;

/**
 * Curve text: {@code BezierSpline a b c { n <n points of five values> }}.
 * Every curve in the Gothic 3 corpus parses with x running 0..1 nondecreasing.
 * The last three point values read as a direction (unit vector) and a handle length.
 */
final class SptCurve {

    /** Tags whose string payloads are curves. */
    static final int[] CURVE_TAGS = {6000, 6001, 6002, 6003, 6004, 6005, 6006, 6007, 6017, 13005};

    record Point(float x, float y, float dirX, float dirY, float length) { }

    final float[] header = new float[3];
    final List<Point> points = new ArrayList<>();

    /** Parse a curve string; null when outside the grammar or any number is non-finite. */
    static SptCurve parse(String text) {
        String[] tokens = text.trim().split("\\s+");
        int[] at = {0};
        if (tokens.length == 0 || !tokens[at[0]++].equals("BezierSpline")) return null;
        SptCurve curve = new SptCurve();
        for (int h = 0; h < 3; h++) {
            Float v = number(tokens, at);
            if (v == null) return null;
            curve.header[h] = v;
        }
        if (at[0] >= tokens.length || !tokens[at[0]++].equals("{")) return null;
        int count;
        try {
            count = Integer.parseInt(tokens[at[0]++]);
        } catch (Exception e) {
            return null;
        }
        for (int i = 0; i < count; i++) {
            float[] v = new float[5];
            for (int s = 0; s < 5; s++) {
                Float n = number(tokens, at);
                if (n == null) return null;
                v[s] = n;
            }
            curve.points.add(new Point(v[0], v[1], v[2], v[3], v[4]));
        }
        if (at[0] >= tokens.length || !tokens[at[0]++].equals("}")) return null;
        return at[0] == tokens.length ? curve : null;
    }

    private static Float number(String[] tokens, int[] at) {
        if (at[0] >= tokens.length) return null;
        try {
            float v = Float.parseFloat(tokens[at[0]++]);
            return Float.isFinite(v) ? v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private float[][] table;

    /**
     * Adanos samples the parametric Bezier curve 500 times and then builds an
     * inverse x-to-y table. The stored direction/length values are Bezier
     * handles: outgoing at the segment start, incoming (negated) at the end.
     */
    /** evaluateSptCurve table lookup: index = trunc(499.0 * x) in double; the
     *  interpolation fraction is computed in double with the exact binary step
     *  constant 0x3f606ab5a0000000, cast to float, then a float multiply-add.
     *  Index 499 uses the endpoint verbatim. */
    float evaluate(float x) {
        float[][] t = table();
        double scaled = 499.0 * (double) x;
        int i = (int) scaled;
        if (i < 0) i = 0;
        if (i >= 499) return t[499][1];
        double step = Double.longBitsToDouble(0x3f606ab5a0000000L);
        float f = (float) (((double) x - (double) i * step) / step);
        return (t[i + 1][1] - t[i][1]) * f + t[i][1];
    }

    /**
     * Nearest-sample lookup, as used by Adanos evaluateSptCurveVariation:
     * idx = floor(x * 499.0 + 0.5) in double precision, clamped to the table.
     * Unlike evaluate() this never interpolates.
     */
    /** evaluateSptCurveVariation lookup: index = trunc(x * 499.0 + 0.5) in double
     *  (the binary uses truncation toward zero of the biased value). */
    float evaluateNearest(float x) {
        float[][] t = table();
        int idx = (int) ((double) x * 499.0 + 0.5);
        if (idx < 0) idx = 0;
        if (idx > 499) idx = 499;
        return t[idx][1];
    }

    private float[][] table() {
        if (table != null) return table;
        // buildSptCurveTable: 500 samples of the parametric curve at parameter
        // i/500.0 (the binary divisor constant is 500.0, not 499.0), then rows
        // 1..498 invert the x-monotone composite at targets i/500.0. Rows 0 and
        // 499 are the first/last control points verbatim.
        float[][] samples = new float[500][2];
        for (int i = 0; i < 500; i++) {
            samples[i] = sample(i / 500f);
        }
        float[][] out = new float[500][2];
        out[0][0] = points.get(0).x();
        out[0][1] = points.get(0).y();
        int segment = 0;
        for (int i = 1; i < 499; i++) {
            float x = i / 500f;
            // Forward scan persisting across rows; if no interval brackets the
            // target the previous segment is reused (binary behavior).
            if (segment < 499) {
                int u = segment;
                while (true) {
                    if (samples[u][0] <= x && x < samples[u + 1][0]) {
                        segment = u;
                        break;
                    }
                    u++;
                    if (u == 499) break;
                }
            }
            float x0 = samples[segment][0];
            float span = samples[segment + 1][0] - x0;
            float f = span == 0f ? 0f : (x - x0) / span;
            out[i][0] = x;
            out[i][1] = (samples[segment + 1][1] - samples[segment][1]) * f + samples[segment][1];
        }
        Point last = points.get(points.size() - 1);
        out[499][0] = last.x();
        out[499][1] = last.y();
        table = out;
        return out;
    }

    /**
     * sampleSptCurve: parameter clamped to [0,1], scaled by (count-1); when the
     * scaled value reaches count-1 the last point is returned verbatim. Handles
     * use the normalized direction scaled by the handle length; interpolation
     * is the binary's exact De Casteljau float arithmetic (not Bernstein).
     */
    private float[] sample(float parameter) {
        int n = points.size();
        if (n == 1) return new float[] {points.get(0).x(), points.get(0).y()};
        float p = Math.min(parameter, 1.0f);
        if (p < 0f) p = 0f;
        float scaled = p * (n - 1);
        Point last = points.get(n - 1);
        if (!(scaled < (float) (n - 1))) {
            return new float[] {last.x(), last.y()};
        }
        int segment = (int) scaled;
        float t = scaled - segment;
        Point a = points.get(segment), b = points.get(segment + 1);
        float[] h0 = handle(a, 1f);
        float[] h1 = handle(b, -1f);
        float p0x = a.x(), p0y = a.y();
        float p1x = b.x(), p1y = b.y();
        float ax = (h0[0] - p0x) * t + p0x;
        float bx = (h1[0] - h0[0]) * t + h0[0];
        float cx = (bx - ax) * t + ax;
        float x = ((((p1x - h1[0]) * t + h1[0]) - bx) * t + bx - cx) * t + cx;
        float ay = (h0[1] - p0y) * t + p0y;
        float by = (h1[1] - h0[1]) * t + h0[1];
        float cy = (by - ay) * t + ay;
        float y = ((((p1y - h1[1]) * t + h1[1]) - by) * t + by - cy) * t + cy;
        return new float[] {x, y};
    }

    /** Curve handle: pos + sign * length * normalize(dir); zero direction stays raw. */
    private static float[] handle(Point point, float sign) {
        float dx = point.dirX(), dy = point.dirY();
        float len2 = dy * dy + dx * dx;
        float mag = (float) Math.sqrt(len2);
        float nx, ny;
        if (len2 == 0f) {
            nx = dx;
            ny = dy;
        } else {
            nx = dx / mag;
            ny = dy / mag;
        }
        return new float[] {
            sign * point.length() * nx + point.x(),
            sign * point.length() * ny + point.y()
        };
    }
}
