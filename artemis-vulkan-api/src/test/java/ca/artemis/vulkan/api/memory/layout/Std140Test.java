package ca.artemis.vulkan.api.memory.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class Std140Test {

    @Test
    void alignUpKeepsAlignedOffsetsUnchanged() {
        assertEquals(0, Std140.alignUp(0, 16));
        assertEquals(16, Std140.alignUp(16, 16));
        assertEquals(64, Std140.alignUp(64, 16));
    }

    @Test
    void alignUpRoundsToNextAlignmentBoundary() {
        assertEquals(16, Std140.alignUp(1, 16));
        assertEquals(32, Std140.alignUp(17, 16));
        assertEquals(8, Std140.alignUp(5, 4));
    }

    @Test
    void alignUpRejectsInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> Std140.alignUp(-1, 16));
        assertThrows(IllegalArgumentException.class, () -> Std140.alignUp(0, 0));
        assertThrows(IllegalArgumentException.class, () -> Std140.alignUp(0, 3));
    }

    @Test
    void exposesExpectedStd140PrimitiveSizesAndAlignments() {
        assertEquals(4, Std140.SCALAR_BYTES);
        assertEquals(8, Std140.VEC2_BYTES);
        assertEquals(12, Std140.VEC3_BYTES);
        assertEquals(16, Std140.VEC4_BYTES);
        assertEquals(64, Std140.MAT4_BYTES);

        assertEquals(4, Std140.SCALAR_ALIGNMENT);
        assertEquals(8, Std140.VEC2_ALIGNMENT);
        assertEquals(16, Std140.VEC3_ALIGNMENT);
        assertEquals(16, Std140.VEC4_ALIGNMENT);
        assertEquals(16, Std140.MAT4_ALIGNMENT);
    }

    @Test
    void arrayStrideRoundsElementAlignmentToVec4Alignment() {
        assertEquals(16, Std140.arrayStride(4, Std140.SCALAR_ALIGNMENT));
        assertEquals(16, Std140.arrayStride(12, Std140.VEC3_ALIGNMENT));
        assertEquals(32, Std140.arrayStride(17, Std140.VEC4_ALIGNMENT));
    }

    @Test
    void arrayStrideRejectsInvalidElementSizes() {
        assertThrows(IllegalArgumentException.class, () -> Std140.arrayStride(0, Std140.SCALAR_ALIGNMENT));
        assertThrows(IllegalArgumentException.class, () -> Std140.arrayStride(-1, Std140.SCALAR_ALIGNMENT));
        assertThrows(IllegalArgumentException.class, () -> Std140.arrayStride(4, 3));
    }
}
