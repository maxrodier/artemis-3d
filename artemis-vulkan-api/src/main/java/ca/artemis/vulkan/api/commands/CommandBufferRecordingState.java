package ca.artemis.vulkan.api.commands;

/**
 * GPU-independent command-buffer recording lifecycle decisions.
 * <p>
 * This models only host-visible recording state. It does not track queue-pending state; callers remain responsible for
 * not resetting or closing command buffers while submitted work is pending.
 */
final class CommandBufferRecordingState {

    private enum State {
        INITIAL,
        RECORDING,
        RECORDED
    }

    private State state = State.INITIAL;

    void validateBegin() {
        if(state == State.RECORDING) {
            throw new IllegalStateException("Command buffer is already recording");
        }
        if(state == State.RECORDED) {
            throw new IllegalStateException("Command buffer must be reset before recording again");
        }
    }

    void validateEnd() {
        if(state != State.RECORDING) {
            throw new IllegalStateException("Command buffer cannot end recording before beginRecording");
        }
    }

    void validateReset() {
        if(state == State.RECORDING) {
            throw new IllegalStateException("Command buffer cannot be reset while recording");
        }
    }

    void validateCommand() {
        if(state != State.RECORDING) {
            throw new IllegalStateException("Command buffer command recorded outside an active recording");
        }
    }

    void validateSubmittable() {
        if(state != State.RECORDED) {
            throw new IllegalStateException("Command buffer must finish recording before queue submission");
        }
    }

    void markRecording() {
        state = State.RECORDING;
    }

    void markRecorded() {
        state = State.RECORDED;
    }

    void markInitial() {
        state = State.INITIAL;
    }
}
