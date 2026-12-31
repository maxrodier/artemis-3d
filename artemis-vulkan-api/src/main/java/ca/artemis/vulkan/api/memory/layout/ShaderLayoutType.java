package ca.artemis.vulkan.api.memory.layout;

/**
 * Primitive shader-memory member types supported by the structured layout builders.
 * <p>
 * Matrices are column-major and currently limited to four-by-four matrices because that is the common uniform type
 * needed by the renderer.
 */
public enum ShaderLayoutType {

    FLOAT(4, 4),
    INT(4, 4),
    UINT(4, 4),
    VEC2(8, 8),
    VEC3(12, 16),
    VEC4(16, 16),
    MAT4(64, 16);

    private final int size;
    private final int alignment;

    ShaderLayoutType(int size, int alignment) {
        this.size = size;
        this.alignment = alignment;
    }

    public int size() {
        return size;
    }

    public int alignment() {
        return alignment;
    }
}
