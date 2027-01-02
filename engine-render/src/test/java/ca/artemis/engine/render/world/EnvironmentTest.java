package ca.artemis.engine.render.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EnvironmentTest {

    @Test
    void oracleSunPathKeepsLongOriginalDay() {
        assertEquals(0.0f, environmentAt(6.0f).sunElevationDeg, 0.05f);
        assertEquals(53.13f, environmentAt(12.0f).sunElevationDeg, 0.05f);
        assertEquals(60.0f, environmentAt(14.0f).sunElevationDeg, 0.05f);
        assertEquals(28.77f, environmentAt(19.0f).sunElevationDeg, 0.05f);
        assertEquals(0.0f, environmentAt(22.0f).sunElevationDeg, 0.05f);
        assertEquals(-60.0f, environmentAt(2.0f).sunElevationDeg, 0.05f);
    }

    @Test
    void oracleSunPathUsesRenderCoordinateBasis() {
        Environment noon = environmentAt(12.0f);
        assertEquals(0.3826834f, noon.sunDirTrue[0], 1e-4f);
        assertEquals(-0.4619398f, noon.sunDirTrue[1], 1e-4f);
        assertEquals(0.8001031f, noon.sunDirTrue[2], 1e-4f);

        Environment evening = environmentAt(19.0f);
        assertEquals(-0.8314696f, evening.sunDirTrue[0], 1e-4f);
        assertEquals(-0.2777851f, evening.sunDirTrue[1], 1e-4f);
        assertEquals(0.4811379f, evening.sunDirTrue[2], 1e-4f);

        Environment afterMidnight = environmentAt(1.0f);
        assertEquals(-0.3826834f, afterMidnight.sunDirTrue[0], 1e-4f);
        assertEquals(0.4619398f, afterMidnight.sunDirTrue[1], 1e-4f);
        assertEquals(-0.8001031f, afterMidnight.sunDirTrue[2], 1e-4f);

        Environment beforeMidnight = environmentAt(23.0f);
        assertEquals(-0.9238795f, beforeMidnight.sunDirTrue[0], 1e-4f);
        assertEquals(0.1913417f, beforeMidnight.sunDirTrue[1], 1e-4f);
        assertEquals(-0.3314136f, beforeMidnight.sunDirTrue[2], 1e-4f);
    }

    @Test
    void automaticExposureIncreasesOnlyTowardNight() {
        Environment noon = environmentAt(12.0f);
        Environment evening = environmentAt(19.0f);
        Environment midnight = environmentAt(0.0f);

        assertEquals(4.2f, noon.exposureBaseline, 0.05f);
        assertEquals(4.2f, noon.exposure, 0.05f);
        assertEquals(4.2f, evening.exposureBaseline, 0.05f);
        assertTrue(midnight.exposureBaseline > 3.5f * noon.exposureBaseline);
    }

    @Test
    void shadowedDirectionUsesUnclampedSunOrMoonWithoutAzimuthSweep() {
        Environment lowSun = environmentAt(21.9f);
        for (int i = 0; i < 3; i++) assertEquals(lowSun.sunDirTrue[i], lowSun.lightDir[i], 1e-5f);
        assertTrue(lowSun.lightDir[2] > 0.0f);
        assertTrue(lowSun.lightDir[2] < 0.08f);

        Environment night = environmentAt(0.0f);
        for (int i = 0; i < 3; i++) assertEquals(night.moonDir[i], night.lightDir[i], 1e-5f);

        Environment noon = environmentAt(12.0f);
        for (int i = 0; i < 3; i++) assertEquals(noon.sunDirTrue[i], noon.lightDir[i], 1e-5f);
    }

    @Test
    void directLightIsContinuousAcrossSunset() {
        Environment before = environmentAt(21.999f);
        Environment after = environmentAt(22.001f);

        assertTrue(before.lightColor[0] < 0.01f);
        assertTrue(after.lightColor[0] < 0.01f);
        assertTrue(environmentAt(12.0f).lightColor[0] > 1.5f);
        assertTrue(environmentAt(0.0f).lightColor[2] > 0.15f);
    }

    @Test
    void oracleAmbientFloorSmoothlySpansSolarNight() {
        Environment midnight = environmentAt(0.0f);
        Environment deepestNight = environmentAt(2.0f);
        Environment noon = environmentAt(12.0f);

        assertTrue(midnight.nightFloorUp[0] > deepestNight.nightFloorUp[0]);
        assertTrue(noon.nightFloorUp[0] > midnight.nightFloorUp[0]);
        assertTrue(midnight.nightFloorUp[2] > midnight.nightFloorUp[0]);
    }

    private static Environment environmentAt(float hour) {
        Environment environment = new Environment();
        environment.setHour(hour);
        return environment;
    }
}
