package ca.artemis.vulkan.api.memory;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import org.junit.jupiter.api.Test;

class VulkanBufferMappingTest {

    @Test
    void duplicatePreservesSourceByteOrder() {
        ByteBuffer mapped = ByteBuffer.allocateDirect(16).order(ByteOrder.LITTLE_ENDIAN);

        ByteBuffer duplicate = VulkanBuffer.duplicatePreservingOrder(mapped);

        assertEquals(ByteOrder.LITTLE_ENDIAN, duplicate.order());
        duplicate.putFloat(0, 1.5f);
        assertEquals(1.5f, mapped.getFloat(0));
    }

    @Test
    void duplicateDoesNotChangeSourcePositionOrLimit() {
        ByteBuffer mapped = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        mapped.position(3);
        mapped.limit(12);

        ByteBuffer duplicate = VulkanBuffer.duplicatePreservingOrder(mapped);

        assertEquals(3, mapped.position());
        assertEquals(12, mapped.limit());
        assertEquals(3, duplicate.position());
        assertEquals(12, duplicate.limit());
    }
}
