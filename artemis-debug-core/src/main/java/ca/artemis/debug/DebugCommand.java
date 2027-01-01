package ca.artemis.debug;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Immutable render-thread debug action requested through an external control transport.
 * <p>
 * Optional output names are constrained to simple file names. Control transports must not provide directory paths;
 * the engine chooses the configured output directory.
 */
public record DebugCommand(DebugCommandType type, Optional<String> resourceName, Optional<String> outputName, Optional<Float> numericValue) {

    private static final Pattern SIMPLE_FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

    public DebugCommand {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(resourceName, "resourceName");
        Objects.requireNonNull(outputName, "outputName");
        Objects.requireNonNull(numericValue, "numericValue");
        resourceName.ifPresent(name -> {
            if(name.isBlank()) {
                throw new IllegalArgumentException("Debug resource name must not be blank");
            }
        });
        outputName.ifPresent(name -> {
            if(!SIMPLE_FILE_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("Debug output name must be a simple file name using letters, digits, '.', '_' or '-'");
            }
        });
        switch(type) {
            case CAPTURE_FRAMEBUFFER -> {
                requireNoResource(type, resourceName);
                requireNoNumericValue(type, numericValue);
            }
            case DUMP_BUFFER -> {
                if(resourceName.isEmpty()) {
                    throw new IllegalArgumentException("Buffer dump commands require a resource name");
                }
                requireNoNumericValue(type, numericValue);
            }
            case DUMP_ALL_BUFFERS -> {
                requireNoResource(type, resourceName);
                requireNoNumericValue(type, numericValue);
                if(outputName.isPresent()) {
                    throw new IllegalArgumentException("Dumping all buffers does not accept one output file name");
                }
            }
            case SET_TIME_OF_DAY -> {
                requireNoResource(type, resourceName);
                if(outputName.isPresent()) {
                    throw new IllegalArgumentException("Setting time of day does not accept an output file name");
                }
                if(numericValue.isEmpty()) {
                    throw new IllegalArgumentException("Setting time of day requires an hour value");
                }
                float hour = numericValue.get();
                if(!Float.isFinite(hour) || hour < 0f || hour >= 24f) {
                    throw new IllegalArgumentException("Time-of-day hour must be finite and in the range [0, 24)");
                }
            }
        }
    }

    public static DebugCommand captureFramebuffer(Optional<String> outputName) {
        return new DebugCommand(DebugCommandType.CAPTURE_FRAMEBUFFER, Optional.empty(), outputName, Optional.empty());
    }

    public static DebugCommand dumpBuffer(String resourceName, Optional<String> outputName) {
        return new DebugCommand(DebugCommandType.DUMP_BUFFER, Optional.ofNullable(resourceName), outputName, Optional.empty());
    }

    public static DebugCommand dumpAllBuffers() {
        return new DebugCommand(DebugCommandType.DUMP_ALL_BUFFERS, Optional.empty(), Optional.empty(), Optional.empty());
    }

    public static DebugCommand setTimeOfDay(float hour) {
        return new DebugCommand(DebugCommandType.SET_TIME_OF_DAY, Optional.empty(), Optional.empty(), Optional.of(hour));
    }

    private static void requireNoResource(DebugCommandType type, Optional<String> resourceName) {
        if(resourceName.isPresent()) {
            throw new IllegalArgumentException(type + " commands must not specify a resource name");
        }
    }

    private static void requireNoNumericValue(DebugCommandType type, Optional<Float> numericValue) {
        if(numericValue.isPresent()) {
            throw new IllegalArgumentException(type + " commands must not specify a numeric value");
        }
    }
}
