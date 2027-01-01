package ca.artemis.engine.maths;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class Matrix4fTest {

    @Test
    void reversedInfinitePerspectiveMapsNearToOneAndDistanceTowardZero() {
        float near = 1.0f;
        float[] projection = Matrix4f.reversedPerspectiveInfinite((float) Math.toRadians(54.4285), 16.0f / 9.0f, near);

        assertEquals(1.0f, projectedDepth(projection, -1.0f), 1e-6f);
        assertEquals(0.1f, projectedDepth(projection, -10.0f), 1e-6f);
        assertEquals(0.001f, projectedDepth(projection, -1000.0f), 1e-6f);
    }

    @Test
    void reversedInfinitePerspectiveObjectWrapperMatchesFactory() {
        float fov = (float) Math.toRadians(60.0);
        float aspect = 4.0f / 3.0f;
        float near = 1.25f;
        assertArrayEquals(
            Matrix4f.reversedPerspectiveInfinite(fov, aspect, near),
            new Matrix4f().initReversedPerspectiveInfinite(fov, aspect, near).toArray(),
            0.0f);
    }

    private static float projectedDepth(float[] projection, float viewZ) {
        float clipZ = projection[10] * viewZ + projection[14];
        float clipW = projection[11] * viewZ + projection[15];
        return clipZ / clipW;
    }
}
