package ca.artemis.engine.render.post;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

class ExposureMeterTest {

    @Test
    void histogramMeasuresTrimmedSceneLuminance() {
        ByteBuffer pixels = ByteBuffer.allocate(16 * 8).order(ByteOrder.nativeOrder());
        for(int i = 0; i < 12; i++) writeHalfPixel(pixels, 0.25f);
        for(int i = 0; i < 4; i++) writeHalfPixel(pixels, 0.001f);
        float meanLog = ExposureMeter.analyseR16G16B16A16(pixels, 4, 4);
        assertEquals(-2.0f, meanLog, 0.25f);
    }

    @Test
    void exposureCorrectsAroundReferenceLightAndClamps() {
        ExposureMeter meter = new ExposureMeter(1f, 64f, 4f, 4f, 1.5f, 0.6f);
        assertEquals(16.8f, meter.update(-7.088f, 4.2f, -5.088f), 0.05f);
        meter = new ExposureMeter(1f, 64f, 4f, 4f, 1.5f, 0.6f);
        assertEquals(4.2f, meter.update(-5.088f, 4.2f, -5.088f), 0.05f);
        meter = new ExposureMeter(1f, 64f, 4f, 4f, 1.5f, 0.6f);
        assertEquals(64.0f, meter.update(-12.0f, 4.2f, -5.088f), 0.05f);
        meter = new ExposureMeter(1f, 64f, 4f, 4f, 1.5f, 0.6f);
        assertEquals(1.0f, meter.update(2.0f, 4.2f, -5.088f), 0.05f);
    }

    @Test
    void adaptationIsTemporalAfterInitialization() {
        ExposureMeter meter = new ExposureMeter(1f, 64f, 4f, 4f, 1.5f, 0.6f);
        meter.reset(4.2f);
        float exposure = meter.update(-7.088f, 4.2f, -5.088f, 1f / 30f);
        assertTrue(exposure > 4.2f);
        assertTrue(exposure < 16.8f);
    }

    @Test
    void adaptationDependsOnElapsedTimeNotUpdateCount() {
        ExposureMeter oneStep = new ExposureMeter(1f, 64f, 4f, 4f, 1.5f, 0.6f);
        ExposureMeter twoSteps = new ExposureMeter(1f, 64f, 4f, 4f, 1.5f, 0.6f);
        oneStep.reset(4.2f);
        twoSteps.reset(4.2f);
        float single = oneStep.update(-7.088f, 4.2f, -5.088f, 0.5f);
        float repeated = twoSteps.update(-7.088f, 4.2f, -5.088f, 0.25f);
        repeated = twoSteps.update(-7.088f, 4.2f, -5.088f, 0.25f);
        assertEquals(single, repeated, 0.01f);
    }

    @Test
    void runtimeTuningCanDisableSceneCorrection() {
        ExposureMeter meter = new ExposureMeter(1f, 64f, 4f, 4f, 1.5f, 0.6f);
        meter.setTuning(new ExposureMeter.Tuning(1f, 64f, 0f, 0f, 1.5f, 0.6f));
        meter.reset(4.2f);
        assertEquals(4.2f, meter.update(-12.0f, 4.2f, -5.088f, 0.5f), 0.001f);
    }

    @Test
    void tuningRejectsNegativeCorrectionAndTimeConstants() {
        assertThrows(IllegalArgumentException.class,
            () -> new ExposureMeter.Tuning(1f, 64f, -0.1f, 0f, 1f, 1f));
        assertThrows(IllegalArgumentException.class,
            () -> new ExposureMeter.Tuning(1f, 64f, 0f, 0f, -0.1f, 1f));
    }

    private static void writeHalfPixel(ByteBuffer out, float value) {
        short half = half(value);
        out.putShort(half).putShort(half).putShort(half).putShort(half(1f));
    }

    private static short half(float value) {
        int bits = Float.floatToRawIntBits(value);
        int sign = (bits >>> 16) & 0x8000;
        int exponent = ((bits >>> 23) & 0xff) - 127 + 15;
        int mantissa = (bits >>> 13) & 0x3ff;
        return (short) (sign | (exponent << 10) | mantissa);
    }
}
