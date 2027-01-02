package ca.artemis.engine.render.world;

import org.lwjgl.glfw.GLFW;

import ca.artemis.engine.core.Keyboard;

/**
 * Time-of-day environment state: the dominant directional light (sun by day, moon by night),
 * ambient colours and fog / sky colour, all derived from one clock. Render space is Z-up and
 * north is +Y; the sun rises in the east (+X), passes south (-Y) and sets in the west (-X).
 *
 * Keys: T pause/resume the clock, Y / U scrub time backward / forward (2 hours per second held).
 * Properties: -Dartemis.time=15.5 (start hour), -Dartemis.dayMinutes=60 (real minutes per day,
 * 0 = clock stopped), -Dartemis.autoExposure=true, -Dartemis.exposure=4.2,
 * -Dartemis.nightExposure=18, -Dartemis.nightFloorScale=0.1. With metering enabled the post
 * chain treats these exposure values as calibration/bounds and adapts to measured scene luminance.
 */
public class Environment {


    public float hour = Float.parseFloat(System.getProperty("artemis.time", "15.5"));
    private final float hoursPerSecond;
    private boolean running = true;
    private float lastLogged = -100f;

    // outputs
    public final float[] lightDir = new float[3];   // unit vector TOWARD the dominant light, Z-up
    public final float[] sunDirTrue = new float[3]; // the real sun direction
    public final float[] sunDir = new float[3];     // unclamped direction toward the sun
    public final float[] moonDir = new float[3];    // unclamped direction toward the moon
    public final float[] lightColor = new float[3]; // linear radiance scale (0 when both lights are down)
    public final float[] skyAmbient = new float[3];
    public final float[] groundAmbient = new float[3];
    public final float[] fogColor = new float[3];   // also used as the sky clear colour
    public float sunElevationDeg;
    /** Scene-linear post exposure actually consumed by the post composite. */
    public float exposure;
    /** Time-of-day exposure baseline before scene-meter correction. */
    public float exposureBaseline;
    /** 0 in daylight .. 1 in the solar-night exposure state used by the meter's reference luminance model. */
    public float exposureNightWeight;
    /** Twilight/night ambient floor in render linear-light units. */
    public final float[] nightFloorUp = new float[3];

    // --- physically based sky (atmosphere mode): the only CPU-side inputs the LUT passes need ---
    /** The sky LUT convention is albedo * pi * L; this tree's lighting has no pi factor (legacy noon sun = 1.98), hence 1. */
    public static final float LIGHT_PI = Float.parseFloat(System.getProperty("artemis.lightPi", "1"));
    public static final float SUN_ILLUM = Float.parseFloat(System.getProperty("artemis.sunIllum", String.valueOf(7.4f / (float) Math.PI)));
    public static final float MOON_ILLUM = 0.115f * Float.parseFloat(System.getProperty("artemis.moonScale", "1.0"));
    public static final float SUN_DISK_GAIN = Float.parseFloat(System.getProperty("artemis.sunDisk", "4.0"));
    public static final float[] MOON_TINT = {0.737f, 0.997f, 1.82f};
    public static final float[] LEGACY_NIGHT_FLOOR_UP = {0.020f, 0.030f, 0.065f};
    public static final float[] ORACLE_NIGHT_AMBIENT_UP = {0.040f, 0.050f, 0.085f};
    public static final float[] ORACLE_DAY_AMBIENT_UP = {0.480f, 0.530f, 0.580f};
    /** weight of moonlight in the atmosphere state: the legacy (1 - dayAmount) */
    public float moonWeight() { return 1f - smooth(-2f, 8f, sunElevationDeg); }
    /** 0..1 cloud cover from Weather: dims the sun, desaturates ambient/fog (set before update) */
    public float overcast = 0f;
    /** 0.03 at night .. 1 in daylight; scales the overcast panorama and overcast fog */
    public float daylight = 1f;

    // ---- sky panoramas (indices into SkyBox.NAMES: night, sunrise, mid_morning, noon, late_afternoon, sunset, dusk_1) ----
    public int skyA = 0, skyB = 0;
    public float skyBlend = 0f;
    public float azOffA, azOffB;       // panorama azimuth minus current light azimuth, per blended panorama
    public float expA = 1f, expB = 1f;
    public boolean skyAvailable = false;
    private float[] skyLightAz = new float[7];
    private float[][] skyHorizon = new float[7][3];
    private float[] skyExposure = new float[7];

    /** keyframes: {hour, panorama index} (hours past 24 wrap: before 4.6 h we use hour + 24) */
    private static final float[][] SKY_KEYS = {
        {4.6f, 0}, {5.8f, 1}, {9.0f, 2}, {12.0f, 3}, {15.5f, 4}, {18.0f, 5}, {18.6f, 6}, {19.4f, 0}, {28.6f, 0}};
    /**
     * Oracle sun direction keyframes, in render coordinates (east, north, up), every two hours.
     * The original environment's long day rises at 06:00 and sets at 22:00; interpolating and
     * renormalizing these keys reproduces the reference vectors at odd hours as well.
     */
    private static final float[][] SUN_DIR_KEYS = {
        {-0.7071068f,  0.3535534f, -0.6123724f}, // 00
        { 0.0000000f,  0.5000000f, -0.8660254f}, // 02
        { 0.7071068f,  0.3535534f, -0.6123724f}, // 04
        { 1.0000000f,  0.0000000f,  0.0000000f}, // 06
        { 0.9238795f, -0.1913417f,  0.3314136f}, // 08
        { 0.7071068f, -0.3535534f,  0.6123724f}, // 10
        { 0.3826834f, -0.4619398f,  0.8001031f}, // 12
        { 0.0000000f, -0.5000000f,  0.8660254f}, // 14
        {-0.3826834f, -0.4619398f,  0.8001031f}, // 16
        {-0.7071068f, -0.3535534f,  0.6123724f}, // 18
        {-0.9238795f, -0.1913417f,  0.3314136f}, // 20
        {-1.0000000f,  0.0000000f,  0.0000000f}, // 22
    };
    private static final float MOON_ELEVATION_DEG = 12f;

    private static void oracleSunDirection(float hour, float[] out) {
        float wrapped = ((hour % 24f) + 24f) % 24f;
        int key = Math.min((int) (wrapped * 0.5f), SUN_DIR_KEYS.length - 1);
        int next = (key + 1) % SUN_DIR_KEYS.length;
        float t = wrapped * 0.5f - key;
        for (int i = 0; i < 3; i++) {
            out[i] = SUN_DIR_KEYS[key][i] + (SUN_DIR_KEYS[next][i] - SUN_DIR_KEYS[key][i]) * t;
        }
        float length = (float) Math.sqrt(out[0] * out[0] + out[1] * out[1] + out[2] * out[2]);
        for (int i = 0; i < 3; i++) out[i] /= length;
    }

    /** Oracle ambient daylight factor: full from 06:00 through 22:00, with four-hour smoothstep transitions. */
    private static float oracleAmbientDayFactor(float hour) {
        float h = ((hour % 24f) + 24f) % 24f;
        if (h >= 6f && h <= 22f) return 1f;
        if (h > 2f && h < 6f) {
            float t = (h - 2f) * 0.25f;
            return t * t * (3f - 2f * t);
        }
        float evening = h < 22f ? h + 24f : h;
        if (evening > 22f && evening < 26f) {
            float t = (evening - 22f) * 0.25f;
            return 1f - t * t * (3f - 2f * t);
        }
        return 0f;
    }

    public float getBaseExposure() {
        return DAY_EXPOSURE;
    }

    public void setSky(float[] lightAz, float[][] horizon, float[] exposure) {
        this.skyLightAz = lightAz;
        this.skyHorizon = horizon;
        this.skyExposure = exposure;
        this.skyAvailable = true;
        recompute();
    }

    /** scale for Gothic 3 baked vertex light, which is time-independent in the data: fades with daylight */
    public float bakedLightScale = 1f;

    private static final float MOON_SCALE = Float.parseFloat(System.getProperty("artemis.moonScale", "1.0"));
    private static final float NIGHT_BAKED_LIGHT = Float.parseFloat(System.getProperty("artemis.bakedNight", "0.12"));
    private static final boolean AUTO_EXPOSURE = Boolean.parseBoolean(System.getProperty("artemis.autoExposure", "true"));
    private static final boolean METERED_EXPOSURE = AUTO_EXPOSURE && Boolean.parseBoolean(System.getProperty("artemis.meteredExposure", "true"));
    private static final float DAY_EXPOSURE = Float.parseFloat(System.getProperty("artemis.exposure", "4.2"));
    private static final float NIGHT_EXPOSURE = Float.parseFloat(System.getProperty("artemis.nightExposure", "18.0"));
    private static final float NIGHT_FLOOR_SCALE = Float.parseFloat(System.getProperty("artemis.nightFloorScale", "0.1"));

    public Environment() {
        float dayMinutes = Float.parseFloat(System.getProperty("artemis.dayMinutes", "60"));
        hoursPerSecond = dayMinutes <= 0 ? 0f : 24f / (dayMinutes * 60f);
        running = hoursPerSecond > 0;
        recompute();
    }

    public void setHour(float hour) {
        if(!Float.isFinite(hour) || hour < 0f || hour >= 24f) {
            throw new IllegalArgumentException("hour must be finite and in the range [0, 24)");
        }
        this.hour = hour;
        recompute();
    }

    public void update(float dt, Keyboard kb) {
        if (kb.isKeyPressed(GLFW.GLFW_KEY_T)) running = !running;
        if (running) hour += hoursPerSecond * dt;
        if (kb.isKeyDown(GLFW.GLFW_KEY_Y)) hour -= 2f * dt;
        if (kb.isKeyDown(GLFW.GLFW_KEY_U)) hour += 2f * dt;
        hour = ((hour % 24f) + 24f) % 24f;
        recompute();
        if (Math.abs(hour - lastLogged) >= 0.25f) {
            lastLogged = hour;
            System.out.printf("[time] %02d:%02d  sun elevation %.0f deg%n", (int) hour, (int) ((hour % 1f) * 60f), sunElevationDeg);
        }
    }

    private static float smooth(float a, float b, float x) {
        float t = Math.max(0f, Math.min(1f, (x - a) / (b - a)));
        return t * t * (3f - 2f * t);
    }

    private static void mix(float[] out, float[] a, float[] b, float t) {
        for (int i = 0; i < 3; i++) out[i] = a[i] + (b[i] - a[i]) * t;
    }

    private static float[] vectorProperty(String name) {
        String value = System.getProperty(name);
        if (value == null || value.isBlank()) return null;
        String[] parts = value.split(",");
        if (parts.length != 3) throw new IllegalArgumentException(name + " must be x,y,z");
        return new float[] {Float.parseFloat(parts[0]), Float.parseFloat(parts[1]), Float.parseFloat(parts[2])};
    }

    private static final float[] SUN_DIR_OVERRIDE = vectorProperty("artemis.sunDir");
    private static final float[] SUN_COLOR_OVERRIDE = vectorProperty("artemis.sunColor");
    private static final float[] AMBIENT_LOW_OVERRIDE = vectorProperty("artemis.ambientLow");
    private static final float[] AMBIENT_HIGH_OVERRIDE = vectorProperty("artemis.ambientHigh");
    private static final float[] FOG_COLOR_OVERRIDE = vectorProperty("artemis.fogColor");
    public final float fogDensity = Float.parseFloat(System.getProperty("artemis.fogDensity", "0"));

    private void recompute() {
        float h = hour < 4.6f ? hour + 24f : hour;
        float[] sun = new float[3];
        oracleSunDirection(hour, sun);
        float el = (float) Math.asin(sun[2]);
        float elDeg = (float) Math.toDegrees(el);
        float az = (float) Math.atan2(sun[1], sun[0]);
        sunElevationDeg = elDeg;

        float dayAmount = smooth(-2f, 8f, elDeg);          // sun contribution
        float twilight = smooth(-8f, 10f, elDeg);          // ambient / sky brightness
        float me = (float) Math.toRadians(MOON_ELEVATION_DEG), mce = (float) Math.cos(me);
        float[] moon = {(float) Math.cos(az + Math.PI) * mce, (float) Math.sin(az + Math.PI) * mce, (float) Math.sin(me)};
        System.arraycopy(sun, 0, sunDirTrue, 0, 3);
        System.arraycopy(sun, 0, sunDir, 0, 3);
        System.arraycopy(moon, 0, moonDir, 0, 3);
        boolean sunUp = sun[2] > 0f;
        System.arraycopy(sunUp ? sun : moon, 0, lightDir, 0, 3);

        float[] warm = {2.30f, 1.30f, 0.62f}, noon = {2.15f, 1.98f, 1.75f};
        float[] sunCol = new float[3];
        mix(sunCol, warm, noon, smooth(0f, 40f, elDeg));
        float[] moonCol = {0.085f * MOON_SCALE, 0.115f * MOON_SCALE, 0.21f * MOON_SCALE};
        float directAmount = sunUp ? smooth(0f, 8f, elDeg) : 1f - smooth(-6f, 0f, elDeg);
        for (int i = 0; i < 3; i++) lightColor[i] = (sunUp ? sunCol[i] : moonCol[i]) * directAmount;

        daylight = 0.03f + 0.97f * twilight;
        float oracleAmbientDay = oracleAmbientDayFactor(hour);
        for (int i = 0; i < 3; i++) {
            float oracleAmbient = ORACLE_NIGHT_AMBIENT_UP[i]
                + (ORACLE_DAY_AMBIENT_UP[i] - ORACLE_NIGHT_AMBIENT_UP[i]) * oracleAmbientDay;
            nightFloorUp[i] = LEGACY_NIGHT_FLOOR_UP[i] + oracleAmbient * NIGHT_FLOOR_SCALE;
        }
        exposureNightWeight = 1f - twilight;
        exposureBaseline = AUTO_EXPOSURE
            ? DAY_EXPOSURE + (NIGHT_EXPOSURE - DAY_EXPOSURE) * exposureNightWeight
            : DAY_EXPOSURE;
        // When metering is active the post chain owns subsequent temporal adaptation; keep
        // the effective exposure continuous instead of resetting it to the time baseline every frame.
        if(!METERED_EXPOSURE || exposure == 0f) exposure = exposureBaseline;
        float oc = overcast;
        for (int i = 0; i < 3; i++) lightColor[i] *= 1f - 0.9f * oc;

        float[] daySky = {0.38f, 0.47f, 0.62f}, nightSky = {0.020f, 0.030f, 0.065f};
        float[] dayGnd = {0.16f, 0.15f, 0.14f}, nightGnd = {0.012f, 0.012f, 0.018f};
        bakedLightScale = NIGHT_BAKED_LIGHT + (1f - NIGHT_BAKED_LIGHT) * twilight;
        mix(skyAmbient, nightSky, daySky, twilight);
        mix(groundAmbient, nightGnd, dayGnd, twilight);
        // overcast: ambient goes grey and keeps ~85% of its level (the sun's loss is only partly made up by sky light)
        float skyLum = 0.3f * skyAmbient[0] + 0.59f * skyAmbient[1] + 0.11f * skyAmbient[2];
        for (int i = 0; i < 3; i++) {
            skyAmbient[i] = (skyAmbient[i] + (skyLum - skyAmbient[i]) * oc) * (1f - 0.15f * oc);
            groundAmbient[i] *= 1f - 0.1f * oc;
        }

        float[] dayFog = {0.50f, 0.62f, 0.75f}, nightFog = {0.015f, 0.022f, 0.048f}, duskFog = {0.78f, 0.50f, 0.38f};
        mix(fogColor, nightFog, dayFog, twilight);
        float dusk = smooth(-6f, 0f, elDeg) * (1f - smooth(4f, 14f, elDeg));
        mix(fogColor, fogColor, duskFog, dusk * 0.6f);

        if (skyAvailable) {
            int k = 0;
            while (k + 2 < SKY_KEYS.length && h >= SKY_KEYS[k + 1][0]) k++;
            float t = Math.max(0f, Math.min(1f, (h - SKY_KEYS[k][0]) / (SKY_KEYS[k + 1][0] - SKY_KEYS[k][0])));
            skyBlend = t * t * (3f - 2f * t);
            skyA = (int) SKY_KEYS[k][1];
            skyB = (int) SKY_KEYS[k + 1][1];
            float sunAz = az, moonAz = az + (float) Math.PI;
            azOffA = skyLightAz[skyA] - (skyA == 0 ? moonAz : sunAz);
            azOffB = skyLightAz[skyB] - (skyB == 0 ? moonAz : sunAz);
            expA = skyExposure[skyA];
            expB = skyExposure[skyB];
            // distance fog matches the sky near the horizon
            for (int i = 0; i < 3; i++) {
                float a = skyHorizon[skyA][i] * expA, b = skyHorizon[skyB][i] * expB;
                fogColor[i] = Math.min(1.2f, a + (b - a) * skyBlend);
            }
            // overcast: fog goes grey, darker with the light level
            float fl = 0.3f * fogColor[0] + 0.59f * fogColor[1] + 0.11f * fogColor[2];
            float grey = Math.min(0.75f, fl * (1f - 0.45f * oc));
            for (int i = 0; i < 3; i++) fogColor[i] += (grey - fogColor[i]) * oc;
        }

        if (SUN_DIR_OVERRIDE != null) {
            System.arraycopy(SUN_DIR_OVERRIDE, 0, sunDir, 0, 3);
            System.arraycopy(SUN_DIR_OVERRIDE, 0, sunDirTrue, 0, 3);
            System.arraycopy(SUN_DIR_OVERRIDE, 0, lightDir, 0, 3);
        }
        if (SUN_COLOR_OVERRIDE != null) System.arraycopy(SUN_COLOR_OVERRIDE, 0, lightColor, 0, 3);
        if (AMBIENT_LOW_OVERRIDE != null) System.arraycopy(AMBIENT_LOW_OVERRIDE, 0, groundAmbient, 0, 3);
        if (AMBIENT_HIGH_OVERRIDE != null) System.arraycopy(AMBIENT_HIGH_OVERRIDE, 0, skyAmbient, 0, 3);
        if (FOG_COLOR_OVERRIDE != null) System.arraycopy(FOG_COLOR_OVERRIDE, 0, fogColor, 0, 3);
    }
}
