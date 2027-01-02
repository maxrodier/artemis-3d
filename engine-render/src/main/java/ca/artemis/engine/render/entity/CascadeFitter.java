package ca.artemis.engine.render.entity;

import ca.artemis.engine.maths.Matrix4f;

/**
 * Fits one texel-snapped orthographic sun cascade to a camera frustum slice (bounding sphere).
 * Holds the grid anchor and centre of the last committed fit; no GPU state.
 */
final class CascadeFitter {

    /** offsetTexels is the light-plane distance from the last committed centre (infinite before the first). */
    record Fit(double[] anchor, double[] center, float offsetTexels, float radius, float texel, float depthRange,
               float[] lightView, float[] viewProjection) {}

    private double[] committedAnchor;
    private double[] committedCenter;

    Fit fit(float[] view, float[] camPos, float tanHalf, float aspect, float near, float far,
            float[] lightDir, float radiusScale, int size) {
        float[] fwd = {-view[2], -view[6], -view[10]};

        // Smallest sphere around the slice: its centre lies on the view axis, pushed towards (and for a wide field
        // of view up to) the far plane, where the far corners are as distant as the near ones.
        float k2 = tanHalf * tanHalf * (1f + aspect * aspect);
        float axial = Math.min(far, (near + far) * 0.5f * (1f + k2));
        float maxR = (float) Math.sqrt((far - axial) * (far - axial) + far * far * k2);
        float[] ctr = new float[3];
        for (int i = 0; i < 3; i++) ctr[i] = camPos[i] + fwd[i] * axial;
        float radius = (float) Math.ceil(maxR * radiusScale * 16f) / 16f;
        float texel = 2f * radius / size;

        double[][] basis = lightBasis(lightDir);
        // The anchor is a grid point kept next to the camera: it is where the grid pivots when the light rotates.
        // It and the cascade centre only ever move by whole texels, so a fixed light keeps the same sampling phase.
        double[] eye = {camPos[0], camPos[1], camPos[2]};
        double[] anchor = committedAnchor != null ? snap(committedAnchor, eye, basis, texel) : eye;
        double[] center = snap(anchor, new double[] {ctr[0], ctr[1], ctr[2]}, basis, texel);
        float offsetTexels = Float.POSITIVE_INFINITY;
        if (committedCenter != null) {
            double dx = 0, dy = 0;
            for (int i = 0; i < 3; i++) {
                dx += basis[0][i] * (center[i] - committedCenter[i]);
                dy += basis[1][i] * (center[i] - committedCenter[i]);
            }
            offsetTexels = (float) (Math.hypot(dx, dy) / texel);
        }

        float projectionMargin = Math.max(0.1f, texel * 4f);
        float depthRange = 2f * (radius + projectionMargin);
        float[] lv = Matrix4f.identity();
        for (int axis = 0; axis < 3; axis++) {
            double translation = 0;
            for (int i = 0; i < 3; i++) {
                lv[i * 4 + axis] = (float) basis[axis][i];
                translation -= basis[axis][i] * center[i];
            }
            lv[12 + axis] = (float) (axis == 2 ? translation - radius - projectionMargin : translation);
        }

        float[] proj = new float[16];
        proj[0] = 1f / radius;
        proj[5] = 1f / radius;
        proj[10] = -1f / depthRange;
        proj[15] = 1f;
        return new Fit(anchor, center, offsetTexels, radius, texel, depthRange, lv, Matrix4f.mul(proj, lv));
    }

    void commit(Fit fit) {
        committedAnchor = fit.anchor();
        committedCenter = fit.center();
    }

    /** The point closest to target that is a whole number of texels (across the light) from origin. */
    private static double[] snap(double[] origin, double[] target, double[][] basis, float texel) {
        double[] result = origin.clone();
        for (int axis = 0; axis < 3; axis++) {
            double offset = 0;
            for (int i = 0; i < 3; i++) offset += basis[axis][i] * (target[i] - origin[i]);
            if (axis < 2) offset = Math.floor(offset / texel + 0.5) * texel;
            for (int i = 0; i < 3; i++) result[i] += basis[axis][i] * offset;
        }
        return result;
    }

    /** Rows of the light-view rotation (right, up, towards the light), Z-up like Matrix4f.lookAt. */
    private static double[][] lightBasis(float[] dir) {
        double length = Math.sqrt((double) dir[0] * dir[0] + (double) dir[1] * dir[1] + (double) dir[2] * dir[2]);
        double[] z = {dir[0] / length, dir[1] / length, dir[2] / length};
        double planar = Math.hypot(z[0], z[1]);
        double[] x = planar < 1e-6 ? new double[] {1, 0, 0} : new double[] {-z[1] / planar, z[0] / planar, 0};
        double[] y = {z[1] * x[2] - z[2] * x[1], z[2] * x[0] - z[0] * x[2], z[0] * x[1] - z[1] * x[0]};
        return new double[][] {x, y, z};
    }
}
