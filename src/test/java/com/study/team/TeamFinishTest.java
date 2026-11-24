package com.study.team;
import com.study.agent.AgentInvocation;
import com.study.permission.Mode;
import com.study.task.Manager;
import com.study.team.runtime.*;
import com.study.team.tasks.ReviewStatus;
import com.study.team.mailbox.Mailbox;
import com.study.team.session.TeamSessionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class TeamFinishTest {
    @TempDir Path project;
    @Test void requiresReviewAndConsumedCompletionThenDetachesWithoutDeletingReports() throws Exception {
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null);
            var store=TeamSessionStore.create(project.resolve("sessions/lead"),"fake")) {
            var created=manager.createTasks("session_a","agent_lead","goal",List.of(
                    new TeamRequests.TaskInput("work","description",List.of("verified"),"alice")));
            var lead=new AgentInvocation("session_a","agent_lead",false,project,Mode.DEFAULT);
            var conflict=assertThrows(TeamFailure.class,()->manager.finish(lead,"finished",List.of("integration")));
            assertTrue(conflict.details().containsKey("blockers"));
            String taskId=created.tasks().getFirst().taskId();
            TeamCompletionDeliveryTest.bind(manager.repository(),created.teamId(),taskId);
            manager.recordResult(created.teamId(),new RunKey("run_a","agent_a",new TaskKey(taskId,1),RunPurpose.TASK),RunEnd.SUCCEEDED,"report","");
            manager.review(lead,taskId,1,ReviewStatus.PASSED,"verified",List.of("tests"));
            assertThrows(TeamFailure.class,()->manager.finish(lead,"finished",List.of("integration")));
            manager.dispatchPending(created.teamId());
            TeamSessionStore.consume(store.conversation(),new Mailbox(manager.repository(),created.teamId()),"agent_lead");
            assertEquals(true,manager.finish(lead,"finished",List.of("integration")).get("teamContextDetached"));
            assertTrue(manager.repository().bindingForSession("session_a").isEmpty());
            var snapshot=manager.repository().read(created.teamId());
            assertEquals(TeamStatus.COMPLETED,snapshot.team().status());
            assertTrue(Files.exists(Path.of(snapshot.tasks().get(taskId).result().artifacts().getFirst())));
        }
    }
}
