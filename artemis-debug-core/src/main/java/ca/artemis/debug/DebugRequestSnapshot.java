package ca.artemis.debug;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable point-in-time view of a debug command request.
 */
public record DebugRequestSnapshot(
    String id,
    DebugCommandType type,
    Optional<String> resourceName,
    DebugRequestStatus status,
    Instant createdAt,
    Optional<Instant> completedAt,
    Optional<String> error,
    List<String> outputFiles
) {
    public DebugRequestSnapshot {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(resourceName, "resourceName");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(completedAt, "completedAt");
        Objects.requireNonNull(error, "error");
        outputFiles = List.copyOf(Objects.requireNonNull(outputFiles, "outputFiles"));
    }
}
