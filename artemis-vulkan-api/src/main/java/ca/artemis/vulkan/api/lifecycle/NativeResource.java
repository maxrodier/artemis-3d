package ca.artemis.vulkan.api.lifecycle;

/**
 * Base class for objects that own native resources with an idempotent close operation.
 * <p>
 * Subclasses implement the actual destruction in {@link #closeResource()}. The public {@link #close()} method is a
 * final template method so idempotence cannot be accidentally bypassed or reimplemented inconsistently.
 * <p>
 * This class does not make the resource thread-safe. Vulkan objects remain externally synchronized objects, and
 * closing must still happen in reverse dependency order after relevant GPU work has completed.
 */
public abstract class NativeResource implements AutoCloseable {

    private boolean closed;

    /**
     * Closes the native resource if it has not already been closed.
     * <p>
     * If {@link #closeResource()} throws, the resource is not marked closed and the close operation may be retried.
     */
    @Override
    public final void close() {
        if(closed) {
            return;
        }
        closeResource();
        closed = true;
    }

    /**
     * Returns whether {@link #close()} has completed successfully.
     *
     * @return true after successful closure
     */
    public final boolean isClosed() {
        return closed;
    }

    /**
     * Verifies that this resource has not been closed.
     *
     * @throws IllegalStateException if the resource is closed
     */
    protected final void requireOpen() {
        if(closed) {
            throw new IllegalStateException(getClass().getSimpleName() + " is closed");
        }
    }

    /**
     * Releases the native resource owned by this object.
     * <p>
     * Implementations must release only resources owned by this object and must use reverse dependency order for
     * composed resources.
     */
    protected abstract void closeResource();
}
