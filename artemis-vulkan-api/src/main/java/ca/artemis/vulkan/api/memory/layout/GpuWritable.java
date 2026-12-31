package ca.artemis.vulkan.api.memory.layout;

import java.nio.ByteBuffer;

/**
 * Writes a structured Java object into GPU-visible memory using the layout expected by shaders.
 */
public interface GpuWritable {

    int byteSize();

    void write(ByteBuffer target, int offset);
}
