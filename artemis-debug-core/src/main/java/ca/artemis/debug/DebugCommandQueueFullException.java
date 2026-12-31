package ca.artemis.debug;

public final class DebugCommandQueueFullException extends RuntimeException {

    public DebugCommandQueueFullException(int maxPendingCommands) {
        super("Debug command queue is full; at most " + maxPendingCommands + " unfinished commands are accepted");
    }
}
