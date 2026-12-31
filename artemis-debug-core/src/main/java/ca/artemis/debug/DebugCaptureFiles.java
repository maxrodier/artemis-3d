package ca.artemis.debug;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * File-output policy and small metadata writer for renderer debug captures.
 */
public final class DebugCaptureFiles {

    private static final Pattern SIMPLE_FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

    private DebugCaptureFiles() {
    }

    public static Path resolveOutput(Path outputDirectory, Optional<String> requestedOutputName, String generatedFileName) throws IOException {
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(requestedOutputName, "requestedOutputName");
        Objects.requireNonNull(generatedFileName, "generatedFileName");
        String fileName = requestedOutputName.orElse(generatedFileName);
        if(!SIMPLE_FILE_NAME.matcher(fileName).matches()) {
            throw new IllegalArgumentException("Debug output file name must be a simple file name");
        }
        Path root = outputDirectory.toAbsolutePath().normalize();
        Files.createDirectories(root);
        return root.resolve(fileName).normalize();
    }

    public static Path writeFramebufferMetadata(Path pngOutput, long frameNumber, int width, int height, int format) throws IOException {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("type", "framebuffer");
        values.put("capturedFrame", frameNumber);
        values.put("width", width);
        values.put("height", height);
        values.put("format", format);
        values.put("outputFile", pngOutput.getFileName().toString());
        return writeMetadata(pngOutput, values);
    }

    public static Path writeBufferMetadata(Path binaryOutput, DebugResourceInfo resource, long capturedFrame) throws IOException {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("type", "buffer");
        values.put("resource", resource.name());
        values.put("capturedFrame", capturedFrame);
        values.put("byteSize", resource.byteSize());
        values.put("elementSize", resource.elementSize());
        values.put("hostVisible", resource.hostVisible());
        if(resource.frameInFlightIndex().isPresent()) {
            values.put("frameInFlightIndex", resource.frameInFlightIndex().getAsInt());
        }
        values.put("outputFile", binaryOutput.getFileName().toString());
        return writeMetadata(binaryOutput, values);
    }

    private static Path writeMetadata(Path primaryOutput, Map<String, Object> values) throws IOException {
        String fileName = primaryOutput.getFileName().toString();
        int extensionIndex = fileName.lastIndexOf('.');
        String baseName = extensionIndex > 0 ? fileName.substring(0, extensionIndex) : fileName;
        Path metadataOutput = primaryOutput.resolveSibling(baseName + ".meta.json");
        Files.writeString(metadataOutput, toJsonObject(values) + System.lineSeparator());
        return metadataOutput;
    }

    private static String toJsonObject(Map<String, Object> values) {
        StringBuilder json = new StringBuilder("{");
        boolean first = true;
        for(Map.Entry<String, Object> entry : values.entrySet()) {
            if(!first) {
                json.append(',');
            }
            first = false;
            json.append('\n').append("  \"").append(escapeJson(entry.getKey())).append("\": ");
            appendJsonValue(json, entry.getValue());
        }
        json.append('\n').append('}');
        return json.toString();
    }

    private static void appendJsonValue(StringBuilder json, Object value) {
        if(value instanceof String string) {
            json.append('\"').append(escapeJson(string)).append('\"');
        } else if(value instanceof Number || value instanceof Boolean) {
            json.append(value);
        } else {
            throw new IllegalArgumentException("Unsupported debug metadata value type: " + value.getClass().getName());
        }
    }

    private static String escapeJson(String value) {
        StringBuilder escaped = new StringBuilder(value.length());
        for(int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch(c) {
                case '\\' -> escaped.append("\\\\");
                case '"' -> escaped.append("\\\"");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if(c < 0x20) {
                        escaped.append(String.format("\\u%04x", (int)c));
                    } else {
                        escaped.append(c);
                    }
                }
            }
        }
        return escaped.toString();
    }
}
