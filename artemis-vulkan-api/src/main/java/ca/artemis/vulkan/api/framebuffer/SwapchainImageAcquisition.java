package ca.artemis.vulkan.api.framebuffer;

/**
 * Typed result of one swapchain image acquisition.
 * <p>
 * An image index is present only for {@link Status#ACQUIRED} and {@link Status#SUBOPTIMAL}. Timeout, not-ready, and
 * out-of-date outcomes do not yield an image and use {@code imageIndex == -1}.
 */
public record SwapchainImageAcquisition(Status status, int imageIndex) {

    public SwapchainImageAcquisition {
        if(status == null) {
            throw new IllegalArgumentException("Swapchain acquisition status must not be null");
        }
        if(status.hasImageIndex() && imageIndex < 0) {
            throw new IllegalArgumentException("Successful swapchain acquisition requires a non-negative image index");
        }
        if(!status.hasImageIndex() && imageIndex != -1) {
            throw new IllegalArgumentException("Unsuccessful swapchain acquisition must use image index -1");
        }
    }

    public boolean hasImage() {
        return status.hasImageIndex();
    }

    public boolean isSuboptimal() {
        return status == Status.SUBOPTIMAL;
    }

    public boolean isOutOfDate() {
        return status == Status.OUT_OF_DATE;
    }

    public enum Status {
        ACQUIRED(true),
        SUBOPTIMAL(true),
        TIMEOUT(false),
        NOT_READY(false),
        OUT_OF_DATE(false);

        private final boolean hasImageIndex;

        Status(boolean hasImageIndex) {
            this.hasImageIndex = hasImageIndex;
        }

        public boolean hasImageIndex() {
            return hasImageIndex;
        }
    }
}
