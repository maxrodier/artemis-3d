package ca.artemis.game.world;

import org.lwjgl.glfw.GLFW;

import ca.artemis.engine.core.Keyboard;
import ca.artemis.engine.render.scene.RenderWeather;

/**
 * Regional weather state: rain, snow, surface wetness / snow cover, overcast and wind.
 * Render space is Z-up, north +Y: Nordmar (y > 450 m) snows, Myrtana (between) has rain episodes,
 * Varant (y < -450 m) stays dry. Keys: 1 clear, 2 rain, 3 snow, 0 automatic (regional).
 * Property -Dartemis.weather=auto|clear|rain|snow (unset = clear, keys disabled).
 */
public class Weather implements RenderWeather {

    public enum Mode { AUTO, CLEAR, RAIN, SNOW }

    /** Weather is off by default (always an Adanos sunny day); -Dartemis.weather=auto|rain|snow re-enables it and the 0-3 keys. */
    private static final boolean WEATHER_ENABLED = System.getProperty("artemis.weather") != null;

    public Mode mode = Mode.valueOf(System.getProperty("artemis.weather", "clear").toUpperCase());
    public float rain, snow;          // current intensity 0..1 (smoothed)
    public float wetness, snowCover;  // surface state 0..1: builds while precipitating, fades slowly
    public float overcast;            // cloud cover 0..1 (drives sky blend, sun dimming, fog)
    public float windX, windY;        // m/s-ish, scales particle drift
    public float indoor;              // 0..1: camera inside a dungeon zone (no precipitation)

    public Weather() {
        if (Boolean.getBoolean("artemis.weatherWarm")) { // start fully developed (for captures)
            rain = mode == Mode.RAIN ? 1f : 0f;
            snow = mode == Mode.SNOW ? 1f : 0f;
            wetness = mode == Mode.RAIN ? 1f : 0f;
            snowCover = mode == Mode.SNOW ? 1f : 0f;
            overcast = Math.max(rain, snow * 0.85f);
        }
    }

    private double clock;
    private float lastLoggedRain = -1, lastLoggedSnow = -1;

    public void update(float dt, float camX, float camY, float camZ, Keyboard kb) {
        clock += dt;
        if (WEATHER_ENABLED) {
            if (kb.isKeyPressed(GLFW.GLFW_KEY_1)) set(Mode.CLEAR);
            if (kb.isKeyPressed(GLFW.GLFW_KEY_2)) set(Mode.RAIN);
            if (kb.isKeyPressed(GLFW.GLFW_KEY_3)) set(Mode.SNOW);
            if (kb.isKeyPressed(GLFW.GLFW_KEY_0)) set(Mode.AUTO);
        }

        indoor = indoorFactor(camX, camY, camZ);

        float targetRain = 0, targetSnow = 0;
        switch (mode) {
            case RAIN: targetRain = 1f; break;
            case SNOW: targetSnow = 1f; break;
            case CLEAR: break;
            default: {
                float e = episode((float) clock);
                if (camY > 450f) targetSnow = 0.35f + 0.65f * e;
                else if (camY > -450f) targetRain = e > 0.55f ? (e - 0.55f) / 0.45f : 0f;
            }
        }
        float k = Math.min(1f, dt * (mode == Mode.AUTO ? 0.2f : 0.5f));
        rain += (targetRain - rain) * k;
        snow += (targetSnow - snow) * k;
        if (rain < 0.002f) rain = 0f;
        if (snow < 0.002f) snow = 0f;

        wetness = clamp01(wetness + (rain > 0.05f ? rain * dt * 0.08f : -dt * 0.004f));
        snowCover = clamp01(snowCover + (snow > 0.05f ? snow * dt * 0.05f : -dt * 0.01f));
        float targetOvercast = Math.max(rain, snow * 0.85f);
        overcast += (targetOvercast - overcast) * Math.min(1f, dt * 0.3f);

        float gust = 0.5f + 0.5f * (float) Math.sin(clock * 0.07);
        windX = (0.6f + 1.8f * gust) * (rain > 0 ? 1f : 0.5f);
        windY = 0.4f * (float) Math.sin(clock * 0.031 + 1.0);

        if (Math.abs(rain - lastLoggedRain) > 0.2f || Math.abs(snow - lastLoggedSnow) > 0.2f) {
            lastLoggedRain = rain; lastLoggedSnow = snow;
            System.out.printf("[weather] mode=%s rain=%.2f snow=%.2f wet=%.2f snowCover=%.2f indoor=%.2f%n",
                mode, rain, snow, wetness, snowCover, indoor);
        }
    }

    private void set(Mode m) {
        mode = m;
        System.out.println("[weather] mode " + m);
    }

    @Override
    public float getRain() {
        return rain;
    }

    @Override
    public float getSnow() {
        return snow;
    }

    @Override
    public float getWetness() {
        return wetness;
    }

    @Override
    public float getSnowCover() {
        return snowCover;
    }

    @Override
    public float getOvercast() {
        return overcast;
    }

    @Override
    public float getWindX() {
        return windX;
    }

    @Override
    public float getWindY() {
        return windY;
    }

    @Override
    public float getIndoor() {
        return indoor;
    }

    /** slow pseudo-random episodes (~5 minute period): 0 = dry spell, 1 = heavy */
    private static float episode(float t) {
        return 0.5f + 0.5f * (float) (Math.sin(t * 0.021) * Math.sin(t * 0.0113 + 2.0));
    }

    private static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    private static float smoothstep(float a, float b, float x) {
        float t = clamp01((x - a) / (b - a));
        return t * t * (3f - 2f * t);
    }

    /** max weight of the 96 dungeon/cave/temple zones at the camera (the 2 authored surface zones are excluded) */
    static float indoorFactor(float cx, float cy, float cz) {
        float best = 0f;
        float[] d = Zones.DATA;
        for (int i = 0; i < Math.min(96, Zones.ZONE_COUNT); i++) {
            int b = i * Zones.ZONE_FLOATS;
            float rx = cx - d[b], ry = cy - d[b + 1], rz = cz - d[b + 2];
            float w;
            if (d[b + 3] < 0.5f) {
                float dist = (float) Math.sqrt(rx * rx + ry * ry + rz * rz);
                w = 1f - smoothstep(d[b + 4], d[b + 5], dist);
            } else {
                float tx = (Math.abs(rx) - d[b + 4]) / Math.max(d[b + 8] - d[b + 4], 0.001f);
                float ty = (Math.abs(ry) - d[b + 5]) / Math.max(d[b + 9] - d[b + 5], 0.001f);
                float tz = (Math.abs(rz) - d[b + 6]) / Math.max(d[b + 10] - d[b + 6], 0.001f);
                w = 1f - clamp01(Math.max(tx, Math.max(ty, tz)));
            }
            best = Math.max(best, w);
        }
        return best;
    }
}
