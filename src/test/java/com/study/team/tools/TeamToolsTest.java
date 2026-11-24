package com.study.team.tools;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.study.agent.AgentInvocation;
import com.study.permission.Mode;
import com.study.task.Manager;
import com.study.team.*;
import com.study.team.runtime.TeamRunControl;
import com.study.tool.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamToolsTest {
    @TempDir Path project;
    final ObjectMapper json=new ObjectMapper();
    @Test void validatesBatchBeforeCreatingAndQueuesOnlyInsideCurrentTeam() throws Exception {
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
            var create=new TaskCreateTool(manager);
            var lead=new AgentInvocation("session_a","agent_lead",false,project,Mode.DEFAULT);
            var context=ToolContext.withCwd(project).withInvocation(lead);
            var invalid=create.execute(context,Map.of("goal","goal","tasks",List.of(
                    Map.of("title","valid","description","d","acceptanceCriteria",List.of("ok")),Map.of("title","invalid"))));
            assertEquals("INVALID_ARGUMENT",json.readTree(invalid.content()).path("error").path("code").asText());
            assertTrue(manager.repository().list().isEmpty());
            var created=create.execute(context,Map.of("goal","goal","tasks",List.of(
                    Map.of("title","work","description","d","acceptanceCriteria",List.of("ok"),"assignee","alice"))));
            assertFalse(created.error(),created.content()); var data=json.readTree(created.content());
            var reservation=manager.reserveMember(lead,data.path("teamName").asText(),"alice");
            var member=new MemberState(reservation.agentId(),"alice",TeamRole.MEMBER,reservation.taskId(),"work","",project.toString(),"","",
                    "DEFAULT",List.of("SendMessage"),"fake",true,"READY",null);
            manager.memberReady(reservation,member);
            var sender=new AgentInvocation("session_b",member.agentId(),true,project,Mode.DEFAULT);
            var memberContext=ToolContext.withCwd(project).withInvocation(sender);
            var send=new SendMessageTool(manager);
            var queued=send.execute(memberContext,Map.of("to","lead","message","中文 quote \" and path \\"));
            assertFalse(queued.error(),queued.content());
            assertEquals("QUEUED",json.readTree(queued.content()).path("deliveryStatus").asText());
            assertEquals(Set.of("messageId","deliveryStatus","waitRequested"),json.readValue(queued.content(),Map.class).keySet());
            var denied=new TaskUpdateTool(manager).execute(memberContext,Map.of("action","review","taskId",reservation.taskId(),
                    "attempt",1,"reviewStatus","PASSED","feedback","ok","evidence",List.of("proof")));
            assertEquals("ROLE_DENIED",json.readTree(denied.content()).path("error").path("code").asText());
            assertTrue(create.execute(memberContext,Map.of("tasks",List.of(Map.of("title","x","description","x","acceptanceCriteria",List.of("ok"))))).error());
            assertEquals("NOT_FOUND",json.readTree(send.execute(context,Map.of("to","not-a-member","message","hello")).content()).path("error").path("code").asText());
        }
    }
    @Test void failedSendNeverRequestsWait() throws Exception {
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
            var created=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("work","d",List.of("ok"),"")));
            Path inbox=manager.repository().memberDir(created.teamId(),"agent_lead").resolve("inbox");
            Files.writeString(inbox,"unavailable inbox");
            var control=new TeamRunControl(()->0,()->0,ignored->{});
            var context=ToolContext.withCwd(project).withInvocation(new AgentInvocation("session_a","agent_lead",false,project,Mode.DEFAULT))
                    .withRunControl(control,"send_a");
            var result=new SendMessageTool(manager).execute(context,Map.of("to","lead","message","hello","waitForMessage",true));
            assertTrue(result.error()); assertEquals("PERSISTENCE_ERROR",json.readTree(result.content()).path("error").path("code").asText());
            assertFalse(control.shouldWaitAtBoundary());
        }
    }
}
