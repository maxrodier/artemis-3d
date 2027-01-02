package ca.artemis.engine.render.scene;

/**
 * Shared instanced-world vertex layout.
 *
 * GPU instances contain a 16-float affine matrix followed by a dedicated vec4 of
 * per-instance metadata. CPU-side instance records append another vec4 with the
 * world-space bounding sphere used only by classification.
 */
public final class InstanceLayout {

    public static final int MATRIX_FLOATS = 16;
    public static final int METADATA_FLOATS = 4;
    public static final int GPU_INSTANCE_FLOATS = MATRIX_FLOATS + METADATA_FLOATS;
    public static final int GPU_INSTANCE_BYTES = GPU_INSTANCE_FLOATS * Float.BYTES;
    public static final int CPU_INSTANCE_FLOATS = GPU_INSTANCE_FLOATS + 4;

    public static final int META_FADE = MATRIX_FLOATS;
    public static final int META_DATA0 = MATRIX_FLOATS + 1;
    public static final int META_DATA1 = MATRIX_FLOATS + 2;
    public static final int META_DATA2 = MATRIX_FLOATS + 3;
    public static final int BOUNDS_CENTER = CPU_INSTANCE_FLOATS - 4;
    public static final int BOUNDS_RADIUS = CPU_INSTANCE_FLOATS - 1;

    private InstanceLayout() {}
}
