package ca.artemis.engine.render.post;

import java.nio.ByteBuffer;

import ca.artemis.engine.render.debug.HdrImageWriter;

/** CPU-side centre-crop scene luminance metering and temporal exposure adaptation. */
public final class ExposureMeter {

    private static final int BINS = 64;
    private static final float MIN_LOG = -14f;
    private static final float MAX_LOG = 8f;
    private static final float KEEP_START = 0.40f;
    private static final float KEEP_END = 0.95f;

    private final float minExposure;
    private final float maxExposure;
    private final float brightenStops;
    private final float darkenStops;
    private final float brightenSeconds;
    private final float darkenSeconds;
    private float currentLogExposure = Float.NaN;

    public ExposureMeter(float minExposure, float maxExposure, float brightenStops, float darkenStops,
        float brightenSeconds, float darkenSeconds) {
        this.minExposure = minExposure;
        this.maxExposure = maxExposure;
        this.brightenStops = brightenStops;
        this.darkenStops = darkenStops;
        this.brightenSeconds = brightenSeconds;
        this.darkenSeconds = darkenSeconds;
    }

    public float update(float measuredMeanLog, float baselineExposure, float referenceMeanLog) {
        return update(measuredMeanLog, baselineExposure, referenceMeanLog, 1f / 30f);
    }

    public float update(float measuredMeanLog, float baselineExposure, float referenceMeanLog, float deltaSeconds) {
        float correction = referenceMeanLog - measuredMeanLog;
        correction = Math.max(-darkenStops, Math.min(brightenStops, correction));
        float targetLog = log2(baselineExposure) + correction;
        targetLog = Math.max(log2(minExposure), Math.min(log2(maxExposure), targetLog));
        if(!Float.isFinite(currentLogExposure)) {
            currentLogExposure = targetLog;
        } else {
            float timeConstant = Math.max(0.001f,
                targetLog > currentLogExposure ? brightenSeconds : darkenSeconds);
            float blend = 1f - (float)Math.exp(-Math.max(0f, deltaSeconds) / timeConstant);
            currentLogExposure += (targetLog - currentLogExposure) * blend;
        }
        return (float) Math.pow(2.0, currentLogExposure);
    }

    public void reset(float exposure) {
        currentLogExposure = log2(exposure);
    }

    public float getCurrentExposure() {
        return Float.isFinite(currentLogExposure) ? (float) Math.pow(2.0, currentLogExposure) : Float.NaN;
    }

    public static float analyseR16G16B16A16(ByteBuffer pixels, int width, int height) {
        int[] bins = new int[BINS];
        int total = 0;
        for(int y = 0; y < height; y++) {
            for(int x = 0; x < width; x++) {
                int offset = (y * width + x) * 8;
                float r = HdrImageWriter.halfToFloat(pixels.getShort(offset));
                float g = HdrImageWriter.halfToFloat(pixels.getShort(offset + 2));
                float b = HdrImageWriter.halfToFloat(pixels.getShort(offset + 4));
                float luminance = 0.2126f * r + 0.7152f * g + 0.0722f * b;
                if(!Float.isFinite(luminance) || luminance <= 0f) continue;
                float log = log2(luminance);
                float normalized = (log - MIN_LOG) / (MAX_LOG - MIN_LOG);
                int bin = Math.max(0, Math.min(BINS - 1, (int) (normalized * BINS)));
                bins[bin]++;
                total++;
            }
        }
        if(total == 0) return log2(1e-6f);

        float keepStart = total * KEEP_START;
        float keepEnd = total * KEEP_END;
        float weightedSum = 0f;
        float kept = 0f;
        float cumulative = 0f;
        float binWidth = (MAX_LOG - MIN_LOG) / BINS;
        for(int bin = 0; bin < BINS; bin++) {
            float start = cumulative;
            float end = cumulative + bins[bin];
            float overlap = Math.max(0f, Math.min(end, keepEnd) - Math.max(start, keepStart));
            if(overlap > 0f) {
                weightedSum += overlap * (MIN_LOG + (bin + 0.5f) * binWidth);
                kept += overlap;
            }
            cumulative = end;
        }
        return kept > 0f ? weightedSum / kept : log2(1e-6f);
    }

    private static float log2(float value) {
        return (float) (Math.log(value) / Math.log(2.0));
    }
}
