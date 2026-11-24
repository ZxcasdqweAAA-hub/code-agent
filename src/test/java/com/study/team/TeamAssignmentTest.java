package com.study.team;
import com.study.agent.AgentInvocation;
import com.study.permission.Mode;
import com.study.task.Manager;
import com.study.team.runtime.*;
import com.study.team.tasks.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamAssignmentTest {
    @TempDir Path project;
    @Test void retryArchivesResultAndReviewAndRejectsOldAttemptOrAnotherTask() throws Exception {
        try (var tasks = new Manager(); var manager = new TeamManager(project.resolve("home"), project, null, tasks, null)) {
            var created = manager.createTasks("session_a", "agent_lead", "goal", List.of(
                    new TeamRequests.TaskInput("work", "description", List.of("verified"), "alice"),
                    new TeamRequests.TaskInput("other", "description", List.of("verified"), "charlie")));
            String taskId = created.tasks().getFirst().taskId();
            TeamCompletionDeliveryTest.bind(manager.repository(), created.teamId(), taskId);
            manager.recordResult(created.teamId(), new RunKey("run_a", "agent_a", new TaskKey(taskId,1),RunPurpose.TASK),
                    RunEnd.SUCCEEDED,"report", "");
            var lead = new AgentInvocation("session_a","agent_lead",false,project,Mode.DEFAULT);
            manager.review(lead,taskId,1,ReviewStatus.FAILED,"needs correction",List.of("missing branch"));
            var result = manager.assign(lead,taskId,1,"bob","fix missing branch");
            assertEquals(2, result.get("attempt")); assertEquals("AWAITING_AGENT",result.get("dispatchStatus"));
            var current = manager.repository().read(created.teamId()).tasks().get(taskId);
            assertEquals(ReviewStatus.PENDING,current.reviewStatus()); assertEquals(Status.PENDING,current.status());
            assertEquals(1,current.results().size()); assertEquals(ReviewStatus.FAILED,current.reviews().getFirst().status());
            assertThrows(TeamFailure.class,()->manager.assign(lead,taskId,1,"bob","stale"));
            assertThrows(TeamFailure.class,()->manager.assign(lead,created.tasks().getLast().taskId(),1,"alice","other task"));
            assertThrows(java.io.IOException.class,()->manager.recordResult(created.teamId(),
                    new RunKey("run_old","agent_a",new TaskKey(taskId,1),RunPurpose.TASK),RunEnd.SUCCEEDED,"late", ""));
        }
    }
}
