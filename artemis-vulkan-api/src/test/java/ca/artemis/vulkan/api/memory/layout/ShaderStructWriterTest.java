package ca.artemis.vulkan.api.memory.layout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

class ShaderStructWriterTest {

    @Test
    void writesFieldsAtCalculatedOffsets() {
        ShaderStructLayout layout = ShaderStructLayout.std140Builder()
            .addFloat()
            .addVec3()
            .addFloat()
            .build();
        ByteBuffer target = ByteBuffer.allocate(layout.size()).order(ByteOrder.LITTLE_ENDIAN);
        ShaderStructWriter writer = new ShaderStructWriter(layout);

        writer.writeFloat(target, 0, 1.5f);
        writer.writeVec3(target, 1, 2.0f, 3.0f, 4.0f);
        writer.writeFloat(target, 2, 5.5f);

        assertEquals(1.5f, target.getFloat(0));
        assertEquals(2.0f, target.getFloat(16));
        assertEquals(3.0f, target.getFloat(20));
        assertEquals(4.0f, target.getFloat(24));
        assertEquals(5.5f, target.getFloat(28));
    }

    @Test
    void writesArrayElementsUsingArrayStride() {
        ShaderStructLayout layout = ShaderStructLayout.std140Builder()
            .addVec2Array(3)
            .build();
        ByteBuffer target = ByteBuffer.allocate(layout.size()).order(ByteOrder.LITTLE_ENDIAN);
        ShaderStructWriter writer = new ShaderStructWriter(layout);

        writer.writeVec2(target, 0, 2, 7.0f, 8.0f);

        assertEquals(7.0f, target.getFloat(32));
        assertEquals(8.0f, target.getFloat(36));
    }

    @Test
    void writesColumnMajorMatrices() {
        ShaderStructLayout layout = ShaderStructLayout.std140Builder()
            .addMat4()
            .build();
        ByteBuffer target = ByteBuffer.allocate(layout.size()).order(ByteOrder.LITTLE_ENDIAN);
        float[] values = new float[16];
        for(int i = 0; i < values.length; i++) {
            values[i] = i + 1;
        }

        new ShaderStructWriter(layout).writeMat4(target, 0, values);

        for(int i = 0; i < values.length; i++) {
            assertEquals(values[i], target.getFloat(i * 4));
        }
    }

    @Test
    void rejectsTypeMismatchAndOutOfRangeWrites() {
        ShaderStructLayout layout = ShaderStructLayout.std140Builder()
            .addFloat()
            .build();
        ByteBuffer target = ByteBuffer.allocate(layout.size()).order(ByteOrder.LITTLE_ENDIAN);
        ShaderStructWriter writer = new ShaderStructWriter(layout);

        assertThrows(IllegalArgumentException.class, () -> writer.writeVec4(target, 0, 1, 2, 3, 4));
        assertThrows(IllegalArgumentException.class, () -> writer.writeFloat(target, 0, 1, 1.0f));
        assertThrows(IllegalArgumentException.class, () -> writer.writeFloat(ByteBuffer.allocate(2), 0, 1.0f));
    }
}
