package com.study.team;
import com.study.team.tasks.*;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class TeamModelTest {
    @Test void completionIsSeparateFromReviewAndVersionsMustMatch() {
        var task = new Task("task_a", "task", "description", "alice", Status.COMPLETED,
                List.of(), List.of(), 1, 1);
        assertEquals(Status.COMPLETED, task.executionStatus());
        assertEquals(ReviewStatus.PENDING, task.reviewStatus());
        assertThrows(IllegalArgumentException.class, () -> new Task("task_a", "task", "description", "alice",
                Status.COMPLETED, List.of(), List.of(), 1, 1, List.of("test"), new Assignment("alice", "agent_a"),
                2, Review.pending(1), null, List.of(), List.of(), ""));
        assertThrows(UnsupportedOperationException.class, () -> task.results().clear());
    }
    @Test void membersRequireOneTaskAndEnabledIsNotAnExecutionRecord() {
        var member = new MemberState("agent_a", "Alice", TeamRole.MEMBER, "task_a", "test", "", "", "", "",
                "default", List.of("ReadFile"), "", true, "READY", null);
        assertEquals("alice", member.normalizedName());
        assertNull(member.lastRun());
        assertFalse(member.enabled(false).enabled());
        assertEquals("task_a", member.enabled(false).taskId());
        assertThrows(IllegalArgumentException.class, () -> new MemberState("agent_b", "Bob", TeamRole.MEMBER,
                "", "", "", "", "", "", "default", List.of(), "", true, "READY", null));
    }
}
