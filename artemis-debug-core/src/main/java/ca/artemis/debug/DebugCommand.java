package ca.artemis.debug;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Immutable render-thread debug action requested through an external control transport.
 * <p>
 * Optional output names are constrained to simple file names. Control transports must not provide directory paths;
 * the engine chooses the configured output directory.
 */
public record DebugCommand(DebugCommandType type, Optional<String> resourceName, Optional<String> outputName,
        Optional<Float> numericValue, Map<String, Float> numericValues) {

    private static final Pattern SIMPLE_FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    private static final Pattern PARAMETER_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,127}");

    public DebugCommand(DebugCommandType type, Optional<String> resourceName, Optional<String> outputName, Optional<Float> numericValue) {
        this(type, resourceName, outputName, numericValue, Map.of());
    }

    public DebugCommand {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(resourceName, "resourceName");
        Objects.requireNonNull(outputName, "outputName");
        Objects.requireNonNull(numericValue, "numericValue");
        numericValues = copyNumericValues(numericValues);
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
                requireNoNumericValues(type, numericValues);
            }
            case DUMP_BUFFER -> {
                if(resourceName.isEmpty()) {
                    throw new IllegalArgumentException("Buffer dump commands require a resource name");
                }
                requireNoNumericValue(type, numericValue);
                requireNoNumericValues(type, numericValues);
            }
            case DUMP_ALL_BUFFERS -> {
                requireNoResource(type, resourceName);
                requireNoNumericValue(type, numericValue);
                requireNoNumericValues(type, numericValues);
                if(outputName.isPresent()) {
                    throw new IllegalArgumentException("Dumping all buffers does not accept one output file name");
                }
            }
            case SET_TIME_OF_DAY -> {
                requireNoResource(type, resourceName);
                requireNoNumericValues(type, numericValues);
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
            case SET_RENDERER_PARAMETERS -> {
                requireNoResource(type, resourceName);
                requireNoNumericValue(type, numericValue);
                if(outputName.isPresent()) {
                    throw new IllegalArgumentException("Setting renderer parameters does not accept an output file name");
                }
                if(numericValues.isEmpty()) {
                    throw new IllegalArgumentException("Setting renderer parameters requires at least one value");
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

    public static DebugCommand setRendererParameters(Map<String, Float> numericValues) {
        return new DebugCommand(DebugCommandType.SET_RENDERER_PARAMETERS, Optional.empty(), Optional.empty(), Optional.empty(), numericValues);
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

    private static void requireNoNumericValues(DebugCommandType type, Map<String, Float> numericValues) {
        if(!numericValues.isEmpty()) {
            throw new IllegalArgumentException(type + " commands must not specify renderer parameter values");
        }
    }

    private static Map<String, Float> copyNumericValues(Map<String, Float> source) {
        Objects.requireNonNull(source, "numericValues");
        Map<String, Float> copy = new LinkedHashMap<>();
        for(Map.Entry<String, Float> entry : source.entrySet()) {
            String name = entry.getKey();
            Float value = entry.getValue();
            if(name == null || !PARAMETER_NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("Renderer parameter names must start with a letter and contain only letters, digits, '_', '.', or '-'");
            }
            if(value == null || !Float.isFinite(value)) {
                throw new IllegalArgumentException("Renderer parameter values must be finite numbers");
            }
            if(copy.putIfAbsent(name, value) != null) {
                throw new IllegalArgumentException("Duplicate renderer parameter: " + name);
            }
        }
        return Collections.unmodifiableMap(copy);
    }
}
