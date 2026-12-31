package ca.artemis.vulkan.api.memory.layout;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import ca.artemis.vulkan.api.builder.SingleUseBuilder;

/**
 * Immutable layout of a shader struct containing primitive scalar, vector, matrix, and fixed-size array members.
 * <p>
 * This class contains no Vulkan state and is therefore directly unit-testable. Nested structs are intentionally not
 * modeled yet; they can be added when a concrete shader requires them.
 */
public final class ShaderStructLayout {

    private final boolean std140;
    private final int size;
    private final int alignment;
    private final List<Field> fields;

    private ShaderStructLayout(boolean std140, int size, int alignment, List<Field> fields) {
        this.std140 = std140;
        this.size = size;
        this.alignment = alignment;
        this.fields = List.copyOf(fields);
    }

    /**
     * Creates a builder using {@code std140} uniform-buffer layout rules.
     *
     * @return std140 struct builder
     */
    public static Builder std140Builder() {
        return new Builder(true);
    }

    /**
     * Creates a builder using {@code std430} storage-buffer layout rules.
     *
     * @return std430 struct builder
     */
    public static Builder std430Builder() {
        return new Builder(false);
    }

    public boolean isStd140() {
        return std140;
    }

    /**
     * Returns the padded byte size of the complete struct.
     *
     * @return struct byte size
     */
    public int size() {
        return size;
    }

    /**
     * Returns the required struct alignment.
     *
     * @return struct alignment in bytes
     */
    public int alignment() {
        return alignment;
    }

    public int fieldCount() {
        return fields.size();
    }

    /**
     * Returns immutable metadata for one field.
     *
     * @param fieldIndex zero-based field index
     * @return field metadata
     */
    public Field field(int fieldIndex) {
        return fields.get(fieldIndex);
    }

    /**
     * Returns the byte offset of a field or, for arrays, of its first element.
     *
     * @param fieldIndex zero-based field index
     * @return byte offset
     */
    public int fieldOffset(int fieldIndex) {
        return field(fieldIndex).offset();
    }

    /**
     * Returns the byte offset of one array element.
     *
     * @param fieldIndex zero-based field index
     * @param arrayIndex zero-based array element index
     * @return byte offset of the element
     */
    public int arrayElementOffset(int fieldIndex, int arrayIndex) {
        Field field = field(fieldIndex);
        if(!field.isArray()) {
            throw new IllegalArgumentException("Field is not an array: " + fieldIndex);
        }
        if(arrayIndex < 0 || arrayIndex >= field.arrayLength()) {
            throw new IllegalArgumentException("Array element index out of range");
        }
        return Math.addExact(field.offset(), Math.multiplyExact(arrayIndex, field.arrayStride()));
    }

    /**
     * Immutable metadata for one struct field.
     */
    public record Field(ShaderLayoutType type, int offset, int arrayStride, int arrayLength) {
        public Field {
            Objects.requireNonNull(type, "type");
            if(offset < 0 || arrayStride <= 0 || arrayLength <= 0) {
                throw new IllegalArgumentException("Invalid shader struct field metadata");
            }
        }

        public boolean isArray() {
            return arrayLength > 1;
        }
    }

    /**
     * Incremental builder for primitive shader struct layouts.
     */
    public static final class Builder extends SingleUseBuilder {

        private final boolean std140;
        private final List<Field> fields = new ArrayList<>();
        private int currentOffset;
        private int maximumAlignment = 1;

        private Builder(boolean std140) {
            this.std140 = std140;
        }

        public Builder addFloat() {
            validateNotConsumed();
            return add(ShaderLayoutType.FLOAT);
        }

        public Builder addInt() {
            validateNotConsumed();
            return add(ShaderLayoutType.INT);
        }

        public Builder addUnsignedInt() {
            validateNotConsumed();
            return add(ShaderLayoutType.UINT);
        }

        public Builder addVec2() {
            validateNotConsumed();
            return add(ShaderLayoutType.VEC2);
        }

        public Builder addVec3() {
            validateNotConsumed();
            return add(ShaderLayoutType.VEC3);
        }

        public Builder addVec4() {
            validateNotConsumed();
            return add(ShaderLayoutType.VEC4);
        }

        public Builder addMat4() {
            validateNotConsumed();
            return add(ShaderLayoutType.MAT4);
        }

        public Builder addFloatArray(int length) {
            validateNotConsumed();
            return addArray(ShaderLayoutType.FLOAT, length);
        }

        public Builder addIntArray(int length) {
            validateNotConsumed();
            return addArray(ShaderLayoutType.INT, length);
        }

        public Builder addUnsignedIntArray(int length) {
            validateNotConsumed();
            return addArray(ShaderLayoutType.UINT, length);
        }

        public Builder addVec2Array(int length) {
            validateNotConsumed();
            return addArray(ShaderLayoutType.VEC2, length);
        }

        public Builder addVec3Array(int length) {
            validateNotConsumed();
            return addArray(ShaderLayoutType.VEC3, length);
        }

        public Builder addVec4Array(int length) {
            validateNotConsumed();
            return addArray(ShaderLayoutType.VEC4, length);
        }

        public Builder addMat4Array(int length) {
            validateNotConsumed();
            return addArray(ShaderLayoutType.MAT4, length);
        }

        /**
         * Adds one non-array member.
         *
         * @param type primitive shader type
         * @return this builder
         */
        public Builder add(ShaderLayoutType type) {
            validateNotConsumed();
            return addMember(type, 1, type.size(), type.alignment());
        }

        /**
         * Adds one fixed-size array member.
         *
         * @param elementType primitive array element type
         * @param length positive array length
         * @return this builder
         */
        public Builder addArray(ShaderLayoutType elementType, int length) {
            validateNotConsumed();
            Objects.requireNonNull(elementType, "elementType");
            if(length <= 1) {
                throw new IllegalArgumentException("Array length must be greater than one; use add() for scalar fields");
            }
            int alignment = elementType.alignment();
            if(std140) {
                alignment = Math.max(alignment, Std140.VEC4_ALIGNMENT);
            }
            int stride = Std140.alignUp(elementType.size(), alignment);
            return addMember(elementType, length, stride, alignment);
        }

        private Builder addMember(ShaderLayoutType type, int arrayLength, int arrayStride, int alignment) {
            Objects.requireNonNull(type, "type");
            int offset = Std140.alignUp(currentOffset, alignment);
            fields.add(new Field(type, offset, arrayStride, arrayLength));
            int memberBytes = arrayLength == 1 ? type.size() : Math.multiplyExact(arrayStride, arrayLength);
            currentOffset = Math.addExact(offset, memberBytes);
            maximumAlignment = Math.max(maximumAlignment, alignment);
            return this;
        }

        /**
         * Builds the immutable struct layout, including final struct padding.
         *
         * @return immutable shader struct layout
         */
        public ShaderStructLayout build() {
            consume();
            if(fields.isEmpty()) {
                throw new IllegalStateException("Shader struct layout requires at least one field");
            }
            int alignment = maximumAlignment;
            if(std140) {
                alignment = Math.max(alignment, Std140.VEC4_ALIGNMENT);
            }
            int size = Std140.alignUp(currentOffset, alignment);
            return new ShaderStructLayout(std140, size, alignment, fields);
        }
    }
}
