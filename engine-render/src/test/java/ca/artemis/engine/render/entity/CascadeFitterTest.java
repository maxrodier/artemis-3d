package ca.artemis.engine.render.entity;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import ca.artemis.engine.maths.Matrix4f;

class CascadeFitterTest {

    private static final int SIZE = 2048;
    private static final float[][] SLICES = {{1f, 12f}, {12f, 40f}, {40f, 160f}, {160f, 600f}};
    private static final float TAN_HALF = (float) Math.tan(Math.toRadians(54.4285 * 0.5));
    private static final float[] CAMERA = {-115.6f, -1083.1f, 43f};
    // sun movement in one 60 Hz step of a 12 minute day
    private static final double SUN_STEP = Math.toRadians(0.0063);

    @Test
    void gridStaysPutUnderOneFrameOfSunMovement() {
        for (float[] slice : SLICES) {
            CascadeFitter fitter = new CascadeFitter();
            CascadeFitter.Fit before = commit(fitter, CAMERA, 0.0, slice, 0.0);
            CascadeFitter.Fit after = commit(fitter, CAMERA, 0.0, slice, SUN_STEP);
            assertDrift(before, after, pointAhead(slice), 0.25);
        }
    }

    @Test
    void gridStaysPutWhileCameraMovesAndTurnsUnderAFixedSun() {
        for (float[] slice : SLICES) {
            CascadeFitter fitter = new CascadeFitter();
            CascadeFitter.Fit first = commit(fitter, CAMERA, 0.0, slice, 0.0);
            CascadeFitter.Fit last = first;
            for (int step = 1; step <= 2000; step++) {
                float[] camera = {CAMERA[0] + step * 0.083f, CAMERA[1] + step * 0.031f, CAMERA[2]};
                last = commit(fitter, camera, step * 0.01, slice, 0.0);
            }
            assertDrift(first, last, pointAhead(slice), 0.05);
        }
    }

    @Test
    void sunMovementPivotsTheGridAtTheCamera() {
        // what is nearest the viewer must move least, wherever the cascade's own centre is
        for (float[] slice : SLICES) {
            CascadeFitter fitter = new CascadeFitter();
            CascadeFitter.Fit before = commit(fitter, CAMERA, 0.0, slice, 0.0);
            CascadeFitter.Fit after = commit(fitter, CAMERA, 0.0, slice, SUN_STEP);
            assertDrift(before, after, CAMERA, 0.02);
        }
    }

    @Test
    void sphereIsTheSmallestThatCoversTheSlice() {
        double k2 = TAN_HALF * TAN_HALF * (1.0 + (16.0 / 9.0) * (16.0 / 9.0));
        for (float[] slice : SLICES) {
            CascadeFitter.Fit fit = commit(new CascadeFitter(), CAMERA, 0.0, slice, 0.0);
            double centre = Math.min(slice[1], (slice[0] + slice[1]) * 0.5 * (1.0 + k2));
            double smallest = Math.sqrt((slice[1] - centre) * (slice[1] - centre) + slice[1] * slice[1] * k2);
            assertTrue(fit.radius() <= smallest * 1.05 + 0.07, "radius " + fit.radius() + " for smallest sphere " + smallest);
            for (float d : slice) {
                for (int sx = -1; sx <= 1; sx += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        float[] corner = {CAMERA[0] + sx * d * TAN_HALF * 16f / 9f, CAMERA[1] + d, CAMERA[2] + sz * d * TAN_HALF};
                        for (int axis = 0; axis < 2; axis++) {
                            double texel = texelCoordinate(fit, corner, axis);
                            assertTrue(texel > 0 && texel < SIZE, "corner outside the map: " + texel);
                        }
                    }
                }
            }
        }
    }

    private static CascadeFitter.Fit commit(CascadeFitter fitter, float[] camera, double yaw, float[] slice, double sunAngle) {
        float fx = (float) Math.sin(yaw), fy = (float) Math.cos(yaw);
        float[] view = Matrix4f.lookAt(camera[0], camera[1], camera[2], camera[0] + fx, camera[1] + fy, camera[2]);
        double azimuth = -Math.PI / 2 + sunAngle, elevation = Math.toRadians(56);
        float[] sun = {(float) (Math.cos(azimuth) * Math.cos(elevation)), (float) (Math.sin(azimuth) * Math.cos(elevation)),
            (float) Math.sin(elevation)};
        CascadeFitter.Fit fit = fitter.fit(view, camera, TAN_HALF, 16f / 9f, slice[0], slice[1], sun, 1.05f, SIZE);
        fitter.commit(fit);
        return fit;
    }

    private static float[] pointAhead(float[] slice) {
        return new float[] {CAMERA[0] + 3f, CAMERA[1] + (slice[0] + slice[1]) * 0.5f, CAMERA[2] - 2f};
    }

    /** Change of the point's sub-texel position on the shadow grid, in texels. */
    private static void assertDrift(CascadeFitter.Fit a, CascadeFitter.Fit b, float[] point, double limit) {
        for (int axis = 0; axis < 2; axis++) {
            double delta = texelCoordinate(b, point, axis) - texelCoordinate(a, point, axis);
            double drift = Math.abs(delta - Math.rint(delta));
            assertTrue(drift < limit, "axis " + axis + " drifted " + drift + " texels (radius " + a.radius() + ")");
        }
    }

    private static double texelCoordinate(CascadeFitter.Fit fit, float[] p, int axis) {
        float[] m = fit.viewProjection();
        double ndc = (double) m[axis] * p[0] + (double) m[4 + axis] * p[1] + (double) m[8 + axis] * p[2] + m[12 + axis];
        return (ndc * 0.5 + 0.5) * SIZE;
    }
}
