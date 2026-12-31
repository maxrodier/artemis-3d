package ca.artemis.debug;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Thread-safe handoff between external debug-control threads and the render thread.
 * <p>
 * Control threads only submit commands and observe immutable snapshots. The render thread polls one command at a time
 * and terminalizes it as completed or failed.
 */
public final class DebugCommandCenter {

    private static final int DEFAULT_MAX_UNFINISHED_COMMANDS = 64;
    private static final int MAX_RETAINED_COMPLETED_REQUESTS = 256;

    private final int maxUnfinishedCommands;
    private final ConcurrentLinkedQueue<PendingCommand> pendingCommands = new ConcurrentLinkedQueue<>();
    private final ConcurrentMap<String, PendingCommand> requests = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<String> completedRequestIds = new ConcurrentLinkedQueue<>();
    private final AtomicInteger unfinishedCommands = new AtomicInteger();

    public DebugCommandCenter() {
        this(DEFAULT_MAX_UNFINISHED_COMMANDS);
    }

    public DebugCommandCenter(int maxUnfinishedCommands) {
        if(maxUnfinishedCommands <= 0) {
            throw new IllegalArgumentException("Maximum unfinished debug command count must be positive");
        }
        this.maxUnfinishedCommands = maxUnfinishedCommands;
    }

    public DebugRequestSnapshot submit(DebugCommand command) {
        Objects.requireNonNull(command, "command");
        if(unfinishedCommands.get() >= maxUnfinishedCommands) {
            throw new DebugCommandQueueFullException(maxUnfinishedCommands);
        }
        PendingCommand pending = new PendingCommand(UUID.randomUUID().toString(), command, this);
        int unfinished = unfinishedCommands.incrementAndGet();
        if(unfinished > maxUnfinishedCommands) {
            unfinishedCommands.decrementAndGet();
            throw new DebugCommandQueueFullException(maxUnfinishedCommands);
        }
        requests.put(pending.id(), pending);
        pendingCommands.add(pending);
        return pending.snapshot();
    }

    /**
     * Polls the next command for render-thread execution.
     *
     * @return the next pending command, or empty when no command is queued
     */
    public Optional<PendingCommand> poll() {
        PendingCommand pending = pendingCommands.poll();
        if(pending == null) {
            return Optional.empty();
        }
        pending.markRunning();
        return Optional.of(pending);
    }

    public Optional<DebugRequestSnapshot> getRequest(String id) {
        PendingCommand pending = requests.get(id);
        return pending == null ? Optional.empty() : Optional.of(pending.snapshot());
    }

    public int getUnfinishedCommandCount() {
        return unfinishedCommands.get();
    }

    private void retainCompletedRequest(String id) {
        completedRequestIds.add(id);
        while(completedRequestIds.size() > MAX_RETAINED_COMPLETED_REQUESTS) {
            String evictedId = completedRequestIds.poll();
            if(evictedId != null) {
                requests.remove(evictedId);
            }
        }
    }

    public static final class PendingCommand {

        private final String id;
        private final DebugCommand command;
        private final Instant createdAt;
        private final DebugCommandCenter commandCenter;
        private DebugRequestStatus status;
        private Instant completedAt;
        private String error;
        private List<String> outputFiles = List.of();

        private PendingCommand(String id, DebugCommand command, DebugCommandCenter commandCenter) {
            this.id = id;
            this.command = command;
            this.createdAt = Instant.now();
            this.commandCenter = commandCenter;
            this.status = DebugRequestStatus.PENDING;
        }

        public String id() {
            return id;
        }

        public DebugCommand command() {
            return command;
        }

        private synchronized void markRunning() {
            if(status == DebugRequestStatus.PENDING) {
                status = DebugRequestStatus.RUNNING;
            }
        }

        public synchronized void complete(List<String> outputFiles) {
            validateRunning();
            this.outputFiles = List.copyOf(Objects.requireNonNull(outputFiles, "outputFiles"));
            this.status = DebugRequestStatus.COMPLETED;
            this.completedAt = Instant.now();
            commandCenter.unfinishedCommands.decrementAndGet();
            commandCenter.retainCompletedRequest(id);
        }

        public synchronized void fail(String error) {
            validateRunning();
            if(error == null || error.isBlank()) {
                error = "Debug command failed";
            }
            this.error = error;
            this.outputFiles = List.of();
            this.status = DebugRequestStatus.FAILED;
            this.completedAt = Instant.now();
            commandCenter.unfinishedCommands.decrementAndGet();
            commandCenter.retainCompletedRequest(id);
        }

        private void validateRunning() {
            if(status != DebugRequestStatus.RUNNING) {
                throw new IllegalStateException("Debug command is not running");
            }
        }

        public synchronized DebugRequestSnapshot snapshot() {
            return new DebugRequestSnapshot(
                id,
                command.type(),
                command.resourceName(),
                status,
                createdAt,
                Optional.ofNullable(completedAt),
                Optional.ofNullable(error),
                outputFiles
            );
        }
    }
}
