package ca.artemis.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.OptionalInt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DebugCaptureFilesTest {

    @TempDir
    Path outputDirectory;

    @Test
    void resolvesSimpleOutputNamesInsideConfiguredDirectory() throws Exception {
        Path output = DebugCaptureFiles.resolveOutput(outputDirectory, Optional.of("frame.png"), "generated.png");

        assertEquals(outputDirectory.toAbsolutePath().normalize().resolve("frame.png"), output);
        assertTrue(Files.isDirectory(outputDirectory));
    }

    @Test
    void rejectsNestedRequestedOutputNames() {
        assertThrows(IllegalArgumentException.class,
            () -> DebugCaptureFiles.resolveOutput(outputDirectory, Optional.of("../frame.png"), "generated.png"));
    }

    @Test
    void writesBufferMetadataBesideBinaryOutput() throws Exception {
        Path output = DebugCaptureFiles.resolveOutput(outputDirectory, Optional.of("vertices.bin"), "generated.bin");
        Files.write(output, new byte[] { 1, 2, 3 });
        DebugResourceInfo resource = new DebugResourceInfo("sprite.vertex[0]", DebugResourceInfo.Kind.BUFFER,
            128, 32, OptionalInt.of(0), true);

        Path metadata = DebugCaptureFiles.writeBufferMetadata(output, resource, 42);

        assertEquals("vertices.meta.json", metadata.getFileName().toString());
        String json = Files.readString(metadata);
        assertTrue(json.contains("\"resource\": \"sprite.vertex[0]\""));
        assertTrue(json.contains("\"byteSize\": 128"));
        assertTrue(json.contains("\"frameInFlightIndex\": 0"));
    }
}
