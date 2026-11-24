package com.study.team;
import com.study.agent.AgentInvocation;
import com.study.permission.Mode;
import com.study.task.Manager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class TeamSpawnTest {
    @TempDir Path project;
    @Test void reservesBeforeSetupAndRecordsFailureForExplicitRetry() throws Exception {
        try (var tasks = new Manager(); var manager = new TeamManager(project.resolve("home"), project, null, tasks, null)) {
            var created = manager.createTasks("session_a", "agent_lead", "goal", List.of(
                    new TeamRequests.TaskInput("task", "description", List.of("verified"), "Alice")));
            var caller = new AgentInvocation("session_a", "agent_lead", false, project, Mode.PLAN);
            assertThrows(TeamFailure.class, () -> manager.reserveMember(caller, created.teamName(), "bob"));
            assertEquals(1, manager.repository().read(created.teamId()).members().size());
            var reservation = manager.reserveMember(caller, created.teamName(), "alice");
            var state = manager.repository().read(created.teamId());
            assertEquals("RESERVED", state.members().get(reservation.agentId()).creationState());
            assertEquals(reservation.agentId(), state.tasks().get(reservation.taskId()).assignment().agentId());
            assertThrows(TeamFailure.class, () -> manager.reserveMember(caller, created.teamName(), "ALICE"));
            manager.memberFailed(reservation, "worktree setup unavailable");
            assertEquals("FAILED", manager.repository().read(created.teamId()).members().get(reservation.agentId()).creationState());
            assertEquals(reservation.agentId(), manager.reserveMember(caller, created.teamName(), "alice").agentId());
        }
    }
}
