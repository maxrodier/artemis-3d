package ca.artemis.engine.render.scene;

/**
 * Fixed weather-zone array layout shared by the renderer shaders. The array capacity is part
 * of the shader ABI; content implementations supply exactly ZONE_COUNT * ZONE_FLOATS values.
 */
public final class ZoneUniformLayout {

    public static final int ZONE_COUNT = 98;
    public static final int ZONE_FLOATS = 24;
    public static final int ZONE_DATA_FLOATS = ZONE_COUNT * ZONE_FLOATS;

    private ZoneUniformLayout() {}
}
