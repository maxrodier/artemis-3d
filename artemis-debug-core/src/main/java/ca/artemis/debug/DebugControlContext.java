package ca.artemis.debug;

import java.util.List;
import java.util.Optional;

/**
 * Narrow engine facade exposed to optional debug-control transports.
 */
public interface DebugControlContext {

    DebugRequestSnapshot submit(DebugCommand command);

    Optional<DebugRequestSnapshot> getRequest(String id);

    List<DebugResourceInfo> listResources();

    DebugRenderStats getRenderStats();
}
