package ca.artemis.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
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

        DebugCommand time = DebugCommand.setTimeOfDay(12f);
        assertEquals(DebugCommandType.SET_TIME_OF_DAY, time.type());
        assertEquals(Optional.of(12f), time.numericValue());

        DebugCommand parameters = DebugCommand.setRendererParameters(Map.of("artemis.exposureBrightenStops", 0.5f));
        assertEquals(DebugCommandType.SET_RENDERER_PARAMETERS, parameters.type());
        assertEquals(0.5f, parameters.numericValues().get("artemis.exposureBrightenStops"));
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
            () -> new DebugCommand(DebugCommandType.DUMP_BUFFER, Optional.empty(), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class,
            () -> new DebugCommand(DebugCommandType.CAPTURE_FRAMEBUFFER, Optional.of("sprite.index"), Optional.empty(), Optional.empty()));
        assertThrows(IllegalArgumentException.class,
            () -> new DebugCommand(DebugCommandType.DUMP_ALL_BUFFERS, Optional.empty(), Optional.of("all.bin"), Optional.empty()));
    }

    @Test
    void validatesRendererParameters() {
        assertThrows(IllegalArgumentException.class, () -> DebugCommand.setRendererParameters(Map.of()));
        assertThrows(IllegalArgumentException.class,
            () -> DebugCommand.setRendererParameters(Map.of("1invalid", 1f)));
        assertThrows(IllegalArgumentException.class,
            () -> DebugCommand.setRendererParameters(Map.of("artemis.exposureBrightenStops", Float.NaN)));
        assertThrows(UnsupportedOperationException.class,
            () -> DebugCommand.setRendererParameters(Map.of("artemis.exposureBrightenStops", 1f))
                .numericValues().put("artemis.exposureDarkenStops", 1f));
    }

    @Test
    void validatesTimeOfDayHour() {
        assertThrows(IllegalArgumentException.class, () -> DebugCommand.setTimeOfDay(-0.1f));
        assertThrows(IllegalArgumentException.class, () -> DebugCommand.setTimeOfDay(24f));
        assertThrows(IllegalArgumentException.class, () -> DebugCommand.setTimeOfDay(Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> DebugCommand.setTimeOfDay(Float.POSITIVE_INFINITY));
    }
}
