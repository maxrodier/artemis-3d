package ca.artemis.vulkan.api.memory.layout;

/**
 * Constants and small calculations for the GLSL {@code std140} uniform-buffer layout.
 * <p>
 * These helpers intentionally expose primitive layout facts only; complete primitive struct layouts can be built with {@link ShaderStructLayout} and written with {@link ShaderStructWriter}.
 */
public final class Std140 {

    public static final int SCALAR_BYTES = 4;
    public static final int VEC2_BYTES = 8;
    public static final int VEC3_BYTES = 12;
    public static final int VEC4_BYTES = 16;
    public static final int MAT4_BYTES = 64;

    public static final int SCALAR_ALIGNMENT = 4;
    public static final int VEC2_ALIGNMENT = 8;
    public static final int VEC3_ALIGNMENT = 16;
    public static final int VEC4_ALIGNMENT = 16;
    public static final int MAT4_ALIGNMENT = 16;

    private Std140() {
    }

    /**
     * Rounds an offset up to the next multiple of an alignment.
     *
     * @param offset byte offset to align
     * @param alignment positive power-of-two alignment
     * @return the smallest aligned offset greater than or equal to {@code offset}
     */
    public static int alignUp(int offset, int alignment) {
        if(offset < 0) {
            throw new IllegalArgumentException("Offset must be zero or greater.");
        }
        if(alignment <= 0 || (alignment & (alignment - 1)) != 0) {
            throw new IllegalArgumentException("Alignment must be a positive power of two.");
        }

        long aligned = (offset + (long) alignment - 1) & ~(alignment - 1L);
        if(aligned > Integer.MAX_VALUE) {
            throw new ArithmeticException("Aligned offset exceeds integer range.");
        }
        return (int) aligned;
    }

    /**
     * Computes the stride between consecutive array elements in {@code std140} layout.
     *
     * @param elementBytes unpadded element size in bytes
     * @param elementAlignment required element alignment in bytes
     * @return the aligned array stride in bytes
     */
    public static int arrayStride(int elementBytes, int elementAlignment) {
        if(elementBytes <= 0) {
            throw new IllegalArgumentException("Element size must be greater than zero.");
        }
        if(elementAlignment <= 0 || (elementAlignment & (elementAlignment - 1)) != 0) {
            throw new IllegalArgumentException("Element alignment must be a positive power of two.");
        }
        return alignUp(elementBytes, Math.max(elementAlignment, VEC4_ALIGNMENT));
    }
}
