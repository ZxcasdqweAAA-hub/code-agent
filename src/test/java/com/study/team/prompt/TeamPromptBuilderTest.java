package com.study.team.prompt;
import com.study.agent.AgentInvocation;
import com.study.permission.Mode;
import com.study.task.Manager;
import com.study.team.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamPromptBuilderTest {
    @TempDir Path project;
    @Test void viewsReflectAssignmentsAndMemberGetsFullTask() throws Exception {
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
            var created=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("work","full description",List.of("acceptance"),"alice")));
            var caller=new AgentInvocation("session_a","agent_lead",false,project,Mode.DEFAULT);
            var lead=new TeamBinding(created.teamId(),"agent_lead",TeamRole.LEAD);
            var first=TeamPromptBuilder.reminder(manager.repository().read(created.teamId()),lead,"directory");
            assertTrue(first.contains("goal")); assertTrue(first.contains("alice"));
            var reservation=manager.reserveMember(caller,created.teamName(),"alice");
            var member=new TeamBinding(created.teamId(),reservation.agentId(),TeamRole.MEMBER);
            var memberView=TeamPromptBuilder.reminder(manager.repository().read(created.teamId()),member,"directory");
            assertTrue(memberView.contains("full description")); assertTrue(memberView.contains("acceptance"));
            assertTrue(memberView.contains(reservation.agentId()));
            assertNotEquals(first,TeamPromptBuilder.reminder(manager.repository().read(created.teamId()),lead,"directory"));
            assertTrue(TeamPromptBuilder.rules(TeamRole.LEAD).contains("finish_team"));
            assertTrue(TeamPromptBuilder.rules(TeamRole.MEMBER).contains("automatically"));
        }
    }
}
