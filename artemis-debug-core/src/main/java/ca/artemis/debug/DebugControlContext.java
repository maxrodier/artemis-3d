package ca.artemis.debug;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Narrow engine facade exposed to optional debug-control transports.
 */
public interface DebugControlContext {

    DebugRequestSnapshot submit(DebugCommand command);

    Optional<DebugRequestSnapshot> getRequest(String id);

    List<DebugResourceInfo> listResources();

    DebugRenderStats getRenderStats();

    /** Current mutable renderer tuning values exposed by the engine, keyed by their stable parameter names. */
    default Map<String, Float> getRendererParameters() {
        return Map.of();
    }
}
