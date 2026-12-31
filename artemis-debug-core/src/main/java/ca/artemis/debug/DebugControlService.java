package ca.artemis.debug;

/**
 * Service-provider interface for optional debug-control transports.
 * <p>
 * Implementations are discovered with {@link java.util.ServiceLoader}. A transport must enqueue commands through the
 * supplied context and must not access renderer or Vulkan objects directly.
 */
public interface DebugControlService extends AutoCloseable {

    void start(DebugControlContext context);

    @Override
    void close();
}
