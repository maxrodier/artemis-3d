package ca.artemis.vulkan.api.memory.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class Std430Test {

    @Test
    void arrayStrideUsesElementAlignmentWithoutVec4Rounding() {
        assertEquals(4, Std430.arrayStride(4, Std430.SCALAR_ALIGNMENT));
        assertEquals(8, Std430.arrayStride(5, Std430.SCALAR_ALIGNMENT));
        assertEquals(16, Std430.arrayStride(12, Std430.VEC3_ALIGNMENT));
    }

    @Test
    void exposesExpectedStd430PrimitiveSizesAndAlignments() {
        assertEquals(4, Std430.SCALAR_BYTES);
        assertEquals(8, Std430.VEC2_BYTES);
        assertEquals(12, Std430.VEC3_BYTES);
        assertEquals(16, Std430.VEC4_BYTES);
        assertEquals(64, Std430.MAT4_BYTES);

        assertEquals(4, Std430.SCALAR_ALIGNMENT);
        assertEquals(8, Std430.VEC2_ALIGNMENT);
        assertEquals(16, Std430.VEC3_ALIGNMENT);
        assertEquals(16, Std430.VEC4_ALIGNMENT);
        assertEquals(16, Std430.MAT4_ALIGNMENT);
    }

    @Test
    void arrayStrideRejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> Std430.arrayStride(0, Std430.SCALAR_ALIGNMENT));
        assertThrows(IllegalArgumentException.class, () -> Std430.arrayStride(4, 3));
    }
}
