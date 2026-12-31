package ca.artemis.vulkan.api.commands;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CommandBufferRecordingStateTest {

    @Test
    void acceptsBeginEndSubmitLifecycle() {
        CommandBufferRecordingState state = new CommandBufferRecordingState();

        state.validateBegin();
        state.markRecording();
        state.validateCommand();
        state.validateEnd();
        state.markRecorded();

        assertDoesNotThrow(state::validateSubmittable);
    }

    @Test
    void rejectsCommandsOutsideRecording() {
        assertThrows(IllegalStateException.class, new CommandBufferRecordingState()::validateCommand);
    }

    @Test
    void rejectsDuplicateBeginAndEndWithoutBegin() {
        CommandBufferRecordingState state = new CommandBufferRecordingState();
        state.validateBegin();
        state.markRecording();

        assertThrows(IllegalStateException.class, state::validateBegin);
        assertThrows(IllegalStateException.class, new CommandBufferRecordingState()::validateEnd);
    }

    @Test
    void requiresResetBeforeRerecording() {
        CommandBufferRecordingState state = new CommandBufferRecordingState();
        state.validateBegin();
        state.markRecording();
        state.validateEnd();
        state.markRecorded();

        assertThrows(IllegalStateException.class, state::validateBegin);
        state.validateReset();
        state.markInitial();
        assertDoesNotThrow(state::validateBegin);
    }

    @Test
    void rejectsResetWhileRecordingAndSubmissionBeforeEnd() {
        CommandBufferRecordingState state = new CommandBufferRecordingState();
        state.validateBegin();
        state.markRecording();

        assertThrows(IllegalStateException.class, state::validateReset);
        assertThrows(IllegalStateException.class, state::validateSubmittable);
    }
}
