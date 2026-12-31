package ca.artemis.vulkan.api.descriptor;

/**
 * Validated description of one push-constant byte range visible to one or more shader stages.
 */
public class PushConstantRange {

    private final int stageFlags;
    private final int offset;
    private final int size;

    /**
     * Creates a push-constant range.
     *
     * @param stageFlags Vulkan shader-stage flags that may access the range
     * @param offset byte offset of the range
     * @param size byte size of the range
     * @throws IllegalArgumentException if the stage flags, offset, or size are invalid
     */
    public PushConstantRange(int stageFlags, int offset, int size) {
        if(stageFlags == 0) {
            throw new IllegalArgumentException("Push constant range stage flags must not be zero");
        }
        if(offset < 0 || offset % 4 != 0) {
            throw new IllegalArgumentException("Push constant range offset must be non-negative and aligned to 4 bytes");
        }
        if(size <= 0 || size % 4 != 0) {
            throw new IllegalArgumentException("Push constant range size must be positive and aligned to 4 bytes");
        }
        this.stageFlags = stageFlags;
        this.offset = offset;
        this.size = size;
    }

    public int getStageFlags() {
        return stageFlags;
    }

    public int getOffset() {
        return offset;
    }

    public int getSize() {
        return size;
    }
}
