package com.study.team;
import com.study.agent.AgentInvocation;
import com.study.permission.Mode;
import com.study.task.Manager;
import com.study.team.runtime.*;
import com.study.team.tasks.ReviewStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class TeamReviewTest {
    @TempDir Path project;
    @Test void onlyLeadCanReviewCurrentCompletedResultWithEvidence() throws Exception {
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
            var created=manager.createTasks("session_a","agent_lead","goal",List.of(
                    new TeamRequests.TaskInput("work","description",List.of("verified"),"alice")));
            String taskId=created.tasks().getFirst().taskId();
            TeamCompletionDeliveryTest.bind(manager.repository(),created.teamId(),taskId);
            var lead=new AgentInvocation("session_a","agent_lead",false,project,Mode.DEFAULT);
            assertThrows(TeamFailure.class,()->manager.review(lead,taskId,1,ReviewStatus.PASSED,"ok",List.of("proof")));
            manager.recordResult(created.teamId(),new RunKey("run_a","agent_a",new TaskKey(taskId,1),RunPurpose.TASK),RunEnd.SUCCEEDED,"report","");
            var member=new AgentInvocation("session_b","agent_a",true,project,Mode.DEFAULT);
            assertEquals("ROLE_DENIED",assertThrows(TeamFailure.class,()->manager.review(member,taskId,1,ReviewStatus.PASSED,"ok",List.of("proof"))).code());
            assertThrows(TeamFailure.class,()->manager.review(lead,taskId,2,ReviewStatus.PASSED,"ok",List.of("proof")));
            assertThrows(TeamFailure.class,()->manager.review(lead,taskId,1,ReviewStatus.PASSED,"ok",List.of()));
            assertEquals("PASSED",manager.review(lead,taskId,1,ReviewStatus.PASSED,"checked output",List.of("actual checks")).get("reviewStatus"));
        }
    }
}
