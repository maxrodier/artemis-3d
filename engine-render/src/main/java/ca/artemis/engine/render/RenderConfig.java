package ca.artemis.engine.render;

/** Renderer-wide feature configuration shared by the pipeline and scene implementations. */
public final class RenderConfig {

    /*
     * Visibility distances are independent renderer configuration, not functions of the
     * currently resident world extent. The main camera uses infinite reversed-Z, so the
     * historical "far plane" value is only a CPU visibility/culling distance.
     *
     * Defaults are fixed world-scale values. Before streaming they approximate the
     * existing radius-5 Faring test configuration; unlike the old worldSize-derived
     * values they do not change when the resident sector radius changes.
     */
    private static final float DEFAULT_CPU_CULL_DISTANCE = 2200f;
    private static final float DEFAULT_FOG_NEAR = 250f;
    private static final float DEFAULT_FOG_FAR = 1900f;
    private static final float DEFAULT_VIEW_EDGE = 2000f;

    private static final float CPU_CULL_DISTANCE = firstProp("artemis.cullDistance", "artemis.farPlane");
    private static final float FOG_NEAR = prop("artemis.fogNear");
    private static final float FOG_FAR = prop("artemis.fogFar");
    private static final float VIEW_EDGE = prop("artemis.viewEdge");

    private static float prop(String name) {
        String v = System.getProperty(name);
        return v == null ? Float.NaN : Float.parseFloat(v);
    }

    private static float firstProp(String preferred, String legacy) {
        float value = prop(preferred);
        return Float.isNaN(value) ? prop(legacy) : value;
    }

    private static float orDefault(float value, float fallback) {
        return Float.isNaN(value) ? fallback : value;
    }

    /** CPU visibility/culling distance in metres; unrelated to the infinite reversed-Z projection. */
    public static float cpuCullDistance() { return orDefault(CPU_CULL_DISTANCE, DEFAULT_CPU_CULL_DISTANCE); }

    /** Legacy linear-fog start distance in metres. */
    public static float fogNear() { return orDefault(FOG_NEAR, DEFAULT_FOG_NEAR); }

    /** Legacy linear-fog end distance in metres. */
    public static float fogFar() { return orDefault(FOG_FAR, DEFAULT_FOG_FAR); }

    /**
     * Adanos view-edge dissolve distance in metres. For compatibility, an explicitly
     * configured legacy artemis.fogFar still acts as the view edge when artemis.viewEdge
     * is absent; setting both properties makes the two distances independent.
     */
    public static float viewEdge() {
        if (!Float.isNaN(VIEW_EDGE)) return VIEW_EDGE;
        return orDefault(FOG_FAR, DEFAULT_VIEW_EDGE);
    }

    /** @deprecated use {@link #cpuCullDistance()}; there is no finite camera far plane. */
    @Deprecated(forRemoval = true)
    public static float farPlane() { return cpuCullDistance(); }

    /** Vertical field of view in degrees; Adanos' default camera uses 0.95 rad (capture-settings camera_vertical_fov_radians). */
    public static final String DEFAULT_FOV_DEGREES = "54.4285";

    private RenderConfig() {}
}
