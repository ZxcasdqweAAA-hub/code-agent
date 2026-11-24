package com.study.task;

import com.study.agent.ApprovalRequest;
import com.study.agent.CancelToken;
import com.study.conversation.ConversationManager;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class BackgroundTaskTest {
    private BackgroundTask task() {
        return new BackgroundTask("test", "test", null, new ConversationManager(), "task", new CancelToken());
    }

    @Test
    void preservesFailureReasonAndClearsApproval() {
        var task = task();
        task.waitForApproval(new PendingApproval("approval", new ApprovalRequest("Read", "{}", "test")));
        task.fail(new IllegalStateException("network unavailable"));
        assertEquals("network unavailable", task.error());
        assertEquals(Status.FAILED, task.status());
        assertNotNull(task.endTime());
        assertNull(task.pendingApproval());
    }

    @Test
    void findsCauseDescriptionAndFallsBackForMissingDescriptions() {
        var task = task();
        task.fail(new RuntimeException(" \n", new IllegalArgumentException("root reason")));
        assertEquals("root reason", task.error());
        task.fail(new IllegalStateException());
        assertEquals(IllegalStateException.class.getName(), task.error());
        task.fail(null);
        assertFalse(task.error().isBlank());
        assertFalse(task.error().contains("Subagent"));
    }

    @Test
    void handlesCyclicCausesWithoutHanging() {
        var first = new RuntimeException();
        var second = new RuntimeException();
        first.initCause(second);
        second.initCause(first);
        var task = task();
        assertTimeoutPreemptively(Duration.ofSeconds(1), () -> task.fail(first));
        assertEquals(RuntimeException.class.getName(), task.error());
    }
}
