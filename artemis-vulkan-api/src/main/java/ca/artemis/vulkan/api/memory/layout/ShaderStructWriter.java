package ca.artemis.vulkan.api.memory.layout;

import java.nio.ByteBuffer;
import java.util.Objects;

/**
 * Writes primitive fields into GPU-visible memory according to a {@link ShaderStructLayout}.
 * <p>
 * The writer uses the byte order of the supplied target buffer. Callers should normally use little-endian direct
 * buffers for GPU data. Type mismatches and array bounds are checked before writing.
 */
public final class ShaderStructWriter {

    private final ShaderStructLayout layout;

    public ShaderStructWriter(ShaderStructLayout layout) {
        this.layout = Objects.requireNonNull(layout, "layout");
    }

    public ShaderStructLayout layout() {
        return layout;
    }

    public void writeFloat(ByteBuffer target, int fieldIndex, float value) {
        writeFloat(target, fieldIndex, 0, value);
    }

    public void writeFloat(ByteBuffer target, int fieldIndex, int arrayIndex, float value) {
        validateType(fieldIndex, ShaderLayoutType.FLOAT);
        target.putFloat(elementOffset(target, fieldIndex, arrayIndex), value);
    }

    public void writeInt(ByteBuffer target, int fieldIndex, int value) {
        writeInt(target, fieldIndex, 0, value);
    }

    public void writeInt(ByteBuffer target, int fieldIndex, int arrayIndex, int value) {
        validateType(fieldIndex, ShaderLayoutType.INT);
        target.putInt(elementOffset(target, fieldIndex, arrayIndex), value);
    }

    public void writeUnsignedInt(ByteBuffer target, int fieldIndex, long value) {
        writeUnsignedInt(target, fieldIndex, 0, value);
    }

    /**
     * Writes a 32-bit unsigned integer supplied as a Java long in the range {@code 0..0xffffffff}.
     */
    public void writeUnsignedInt(ByteBuffer target, int fieldIndex, int arrayIndex, long value) {
        validateType(fieldIndex, ShaderLayoutType.UINT);
        if(value < 0 || value > 0xffff_ffffL) {
            throw new IllegalArgumentException("Unsigned 32-bit value out of range");
        }
        target.putInt(elementOffset(target, fieldIndex, arrayIndex), (int)value);
    }

    public void writeVec2(ByteBuffer target, int fieldIndex, float x, float y) {
        writeVec2(target, fieldIndex, 0, x, y);
    }

    public void writeVec2(ByteBuffer target, int fieldIndex, int arrayIndex, float x, float y) {
        validateType(fieldIndex, ShaderLayoutType.VEC2);
        int offset = elementOffset(target, fieldIndex, arrayIndex);
        target.putFloat(offset, x);
        target.putFloat(offset + 4, y);
    }

    public void writeVec3(ByteBuffer target, int fieldIndex, float x, float y, float z) {
        writeVec3(target, fieldIndex, 0, x, y, z);
    }

    public void writeVec3(ByteBuffer target, int fieldIndex, int arrayIndex, float x, float y, float z) {
        validateType(fieldIndex, ShaderLayoutType.VEC3);
        int offset = elementOffset(target, fieldIndex, arrayIndex);
        target.putFloat(offset, x);
        target.putFloat(offset + 4, y);
        target.putFloat(offset + 8, z);
    }

    public void writeVec4(ByteBuffer target, int fieldIndex, float x, float y, float z, float w) {
        writeVec4(target, fieldIndex, 0, x, y, z, w);
    }

    public void writeVec4(ByteBuffer target, int fieldIndex, int arrayIndex, float x, float y, float z, float w) {
        validateType(fieldIndex, ShaderLayoutType.VEC4);
        int offset = elementOffset(target, fieldIndex, arrayIndex);
        target.putFloat(offset, x);
        target.putFloat(offset + 4, y);
        target.putFloat(offset + 8, z);
        target.putFloat(offset + 12, w);
    }

    /**
     * Writes a column-major four-by-four matrix.
     *
     * @param target target buffer
     * @param fieldIndex field index
     * @param columnMajorValues sixteen matrix values in column-major order
     */
    public void writeMat4(ByteBuffer target, int fieldIndex, float[] columnMajorValues) {
        writeMat4(target, fieldIndex, 0, columnMajorValues);
    }

    public void writeMat4(ByteBuffer target, int fieldIndex, int arrayIndex, float[] columnMajorValues) {
        validateType(fieldIndex, ShaderLayoutType.MAT4);
        Objects.requireNonNull(columnMajorValues, "columnMajorValues");
        if(columnMajorValues.length != 16) {
            throw new IllegalArgumentException("A mat4 requires exactly sixteen column-major values");
        }
        int offset = elementOffset(target, fieldIndex, arrayIndex);
        for(int i = 0; i < 16; i++) {
            target.putFloat(offset + i * 4, columnMajorValues[i]);
        }
    }

    private int elementOffset(ByteBuffer target, int fieldIndex, int arrayIndex) {
        Objects.requireNonNull(target, "target");
        ShaderStructLayout.Field field = layout.field(fieldIndex);
        int offset = field.isArray() ? layout.arrayElementOffset(fieldIndex, arrayIndex) : field.offset();
        if(!field.isArray() && arrayIndex != 0) {
            throw new IllegalArgumentException("Non-array field only supports array index zero");
        }
        int end = Math.addExact(offset, field.type().size());
        if(end > target.capacity()) {
            throw new IllegalArgumentException("Shader struct write exceeds target buffer capacity");
        }
        return offset;
    }

    private void validateType(int fieldIndex, ShaderLayoutType expectedType) {
        ShaderLayoutType actualType = layout.field(fieldIndex).type();
        if(actualType != expectedType) {
            throw new IllegalArgumentException("Shader field type mismatch: expected " + actualType + " write method, not " + expectedType);
        }
    }
}
