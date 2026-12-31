package ca.artemis.debug;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;

class DebugCommandCenterTest {

    @Test
    void submittedCommandTransitionsThroughPendingRunningAndCompleted() {
        DebugCommandCenter center = new DebugCommandCenter();
        DebugRequestSnapshot submitted = center.submit(DebugCommand.captureFramebuffer(Optional.empty()));

        assertEquals(DebugRequestStatus.PENDING, submitted.status());
        assertEquals(1, center.getUnfinishedCommandCount());

        DebugCommandCenter.PendingCommand pending = center.poll().orElseThrow();
        assertEquals(DebugRequestStatus.RUNNING, center.getRequest(submitted.id()).orElseThrow().status());

        pending.complete(List.of("/tmp/frame.png"));

        DebugRequestSnapshot completed = center.getRequest(submitted.id()).orElseThrow();
        assertEquals(DebugRequestStatus.COMPLETED, completed.status());
        assertEquals(List.of("/tmp/frame.png"), completed.outputFiles());
        assertTrue(completed.completedAt().isPresent());
        assertEquals(0, center.getUnfinishedCommandCount());
    }

    @Test
    void failedCommandRetainsError() {
        DebugCommandCenter center = new DebugCommandCenter();
        DebugRequestSnapshot submitted = center.submit(DebugCommand.dumpAllBuffers());
        DebugCommandCenter.PendingCommand pending = center.poll().orElseThrow();

        pending.fail("readback failed");

        DebugRequestSnapshot failed = center.getRequest(submitted.id()).orElseThrow();
        assertEquals(DebugRequestStatus.FAILED, failed.status());
        assertEquals(Optional.of("readback failed"), failed.error());
        assertEquals(0, center.getUnfinishedCommandCount());
    }

    @Test
    void rejectsCommandsBeyondCapacity() {
        DebugCommandCenter center = new DebugCommandCenter(1);
        center.submit(DebugCommand.captureFramebuffer(Optional.empty()));

        assertThrows(DebugCommandQueueFullException.class,
            () -> center.submit(DebugCommand.captureFramebuffer(Optional.empty())));
    }

    @Test
    void capacityIsReleasedAfterCompletion() {
        DebugCommandCenter center = new DebugCommandCenter(1);
        center.submit(DebugCommand.captureFramebuffer(Optional.empty()));
        DebugCommandCenter.PendingCommand pending = center.poll().orElseThrow();
        pending.complete(List.of());

        center.submit(DebugCommand.captureFramebuffer(Optional.empty()));

        assertEquals(1, center.getUnfinishedCommandCount());
    }

    @Test
    void completingBeforePollIsRejected() {
        DebugCommandCenter center = new DebugCommandCenter();
        center.submit(DebugCommand.captureFramebuffer(Optional.empty()));

        DebugCommandCenter.PendingCommand pending = center.poll().orElseThrow();
        pending.complete(List.of());

        assertThrows(IllegalStateException.class, () -> pending.complete(List.of()));
        assertThrows(IllegalStateException.class, () -> pending.fail("too late"));
    }
}
