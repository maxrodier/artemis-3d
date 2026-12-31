package ca.artemis.vulkan.api.builder;

/**
 * Base consumption state for Vulkan API builders.
 * <p>
 * Builders are single-use: once any terminal build method succeeds or fails, the builder cannot be configured or built
 * again. This removes ambiguous interactions between builder mutation, builder reuse, and previously built objects.
 */
public abstract class SingleUseBuilder {

    private boolean consumed;

    /**
     * Validates that this builder has not been consumed.
     *
     * @throws IllegalStateException if a terminal build method was already called
     */
    protected final void validateNotConsumed() {
        if(consumed) {
            throw new IllegalStateException(getClass().getSimpleName() + " instances are single-use; create a new builder");
        }
    }

    /**
     * Marks this builder as consumed before a terminal build operation begins.
     *
     * @throws IllegalStateException if a terminal build method was already called
     */
    protected final void consume() {
            validateNotConsumed();
        consumed = true;
    }
}
