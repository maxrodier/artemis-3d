package ca.artemis.vulkan.api.memory.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class ShaderStructLayoutTest {

    @Test
    void std140AlignsVectorAndScalarFields() {
        ShaderStructLayout layout = ShaderStructLayout.std140Builder()
            .addFloat()
            .addVec3()
            .addFloat()
            .build();

        assertEquals(0, layout.fieldOffset(0));
        assertEquals(16, layout.fieldOffset(1));
        assertEquals(28, layout.fieldOffset(2));
        assertEquals(32, layout.size());
        assertEquals(16, layout.alignment());
    }

    @Test
    void std140ScalarArraysUseVec4Stride() {
        ShaderStructLayout layout = ShaderStructLayout.std140Builder()
            .addFloatArray(3)
            .addFloat()
            .build();

        assertEquals(16, layout.field(0).arrayStride());
        assertEquals(0, layout.arrayElementOffset(0, 0));
        assertEquals(16, layout.arrayElementOffset(0, 1));
        assertEquals(32, layout.arrayElementOffset(0, 2));
        assertEquals(48, layout.fieldOffset(1));
        assertEquals(64, layout.size());
    }

    @Test
    void std430ScalarArraysUseScalarStride() {
        ShaderStructLayout layout = ShaderStructLayout.std430Builder()
            .addFloatArray(3)
            .addFloat()
            .build();

        assertEquals(4, layout.field(0).arrayStride());
        assertEquals(4, layout.arrayElementOffset(0, 1));
        assertEquals(8, layout.arrayElementOffset(0, 2));
        assertEquals(12, layout.fieldOffset(1));
        assertEquals(16, layout.size());
    }

    @Test
    void std430VectorArraysUseVectorAlignment() {
        ShaderStructLayout layout = ShaderStructLayout.std430Builder()
            .addVec2Array(3)
            .build();

        assertEquals(8, layout.field(0).arrayStride());
        assertEquals(24, layout.size());
    }

    @Test
    void std140VectorArraysAreRoundedToVec4Stride() {
        ShaderStructLayout layout = ShaderStructLayout.std140Builder()
            .addVec2Array(3)
            .build();

        assertEquals(16, layout.field(0).arrayStride());
        assertEquals(48, layout.size());
    }

    @Test
    void rejectsInvalidLayoutsAndArrayAccess() {
        assertThrows(IllegalStateException.class, () -> ShaderStructLayout.std140Builder().build());
        assertThrows(IllegalArgumentException.class, () -> ShaderStructLayout.std140Builder().addFloatArray(1));

        ShaderStructLayout layout = ShaderStructLayout.std140Builder().addFloat().build();
        assertThrows(IllegalArgumentException.class, () -> layout.arrayElementOffset(0, 0));
    }
    @Test
    void layoutBuilderIsSingleUse() {
        ShaderStructLayout.Builder builder = ShaderStructLayout.std140Builder().addFloat();

        builder.build();

        assertThrows(IllegalStateException.class, builder::build);
        assertThrows(IllegalStateException.class, builder::addInt);
    }

}
