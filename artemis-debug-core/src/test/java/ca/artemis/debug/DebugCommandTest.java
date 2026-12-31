package ca.artemis.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;

import org.junit.jupiter.api.Test;

class DebugCommandTest {

    @Test
    void factoriesCreateValidatedCommands() {
        DebugCommand framebuffer = DebugCommand.captureFramebuffer(Optional.of("frame.png"));
        DebugCommand buffer = DebugCommand.dumpBuffer("sprite.vertex[0]", Optional.of("vertices.bin"));
        DebugCommand all = DebugCommand.dumpAllBuffers();

        assertEquals(DebugCommandType.CAPTURE_FRAMEBUFFER, framebuffer.type());
        assertEquals(Optional.of("frame.png"), framebuffer.outputName());
        assertEquals(DebugCommandType.DUMP_BUFFER, buffer.type());
        assertEquals(Optional.of("sprite.vertex[0]"), buffer.resourceName());
        assertEquals(DebugCommandType.DUMP_ALL_BUFFERS, all.type());
    }

    @Test
    void rejectsDirectoryOutputNames() {
        assertThrows(IllegalArgumentException.class, () -> DebugCommand.captureFramebuffer(Optional.of("../frame.png")));
        assertThrows(IllegalArgumentException.class, () -> DebugCommand.captureFramebuffer(Optional.of("captures/frame.png")));
        assertThrows(IllegalArgumentException.class, () -> DebugCommand.captureFramebuffer(Optional.of("frame name.png")));
    }

    @Test
    void validatesTypeSpecificShape() {
        assertThrows(IllegalArgumentException.class,
            () -> new DebugCommand(DebugCommandType.DUMP_BUFFER, Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class,
            () -> new DebugCommand(DebugCommandType.CAPTURE_FRAMEBUFFER, Optional.of("sprite.index"), Optional.empty()));
        assertThrows(IllegalArgumentException.class,
            () -> new DebugCommand(DebugCommandType.DUMP_ALL_BUFFERS, Optional.empty(), Optional.of("all.bin")));
    }
}
