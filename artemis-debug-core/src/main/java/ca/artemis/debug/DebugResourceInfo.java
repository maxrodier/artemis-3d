package ca.artemis.debug;

import java.util.Objects;
import java.util.OptionalInt;

/**
 * Immutable description of a renderer resource exposed to debug-control transports.
 */
public record DebugResourceInfo(
    String name,
    Kind kind,
    long byteSize,
    long elementSize,
    OptionalInt frameInFlightIndex,
    boolean hostVisible
) {

    public DebugResourceInfo {
        if(name == null || name.isBlank()) {
            throw new IllegalArgumentException("Debug resource name must not be blank");
        }
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(frameInFlightIndex, "frameInFlightIndex");
        if(byteSize < 0 || elementSize < 0) {
            throw new IllegalArgumentException("Debug resource sizes must not be negative");
        }
    }

    public static DebugResourceInfo framebuffer(String name) {
        return new DebugResourceInfo(name, Kind.FRAMEBUFFER, 0, 0, OptionalInt.empty(), false);
    }

    public enum Kind {
        BUFFER,
        FRAMEBUFFER
    }
}
