package ca.artemis.engine.render;

/** Renderer-wide feature configuration shared by the pipeline and scene implementations. */
public final class RenderConfig {

    /** Deferred path: opaque + alpha-tested -> G-buffer, water + blended -> forward after the lighting resolve.
     *  Default since 2026-12-23; -Dartemis.forward=true falls back to the legacy forward-only renderer. */
    public static final boolean DEFERRED = !Boolean.getBoolean("artemis.forward");

    /** Explicit render distances (metres). Unset (NaN) = derive from the loaded world size, as before. */
    private static final float FAR = prop("artemis.farPlane"), FOG_NEAR = prop("artemis.fogNear"), FOG_FAR = prop("artemis.fogFar");

    private static float prop(String name) {
        String v = System.getProperty(name);
        return v == null ? Float.NaN : Float.parseFloat(v);
    }

    public static float farPlane(float worldSize) { return Float.isNaN(FAR) ? worldSize * 2.0f : FAR; }
    public static float fogNear(float worldSize) { return Float.isNaN(FOG_NEAR) ? worldSize * 0.25f : FOG_NEAR; }
    /** View radius of the Adanos fog (content dissolves into the haze over its outer 15 %); the loaded content reaches ~1.8x the window size. */
    public static float viewEdge(float worldSize) { return Float.isNaN(FOG_FAR) ? worldSize * 1.9f : FOG_FAR; }
    public static float fogFar(float worldSize) { return Float.isNaN(FOG_FAR) ? worldSize * 0.95f : FOG_FAR; }

    /** Vertical field of view in degrees; Adanos' default camera uses 0.95 rad (capture-settings camera_vertical_fov_radians). */
    public static final String DEFAULT_FOV_DEGREES = "54.4285";

    private RenderConfig() {}
}
