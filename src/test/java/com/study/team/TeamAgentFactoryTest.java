package com.study.team;
import com.study.agent.*;
import com.study.hook.HookRuntime;
import com.study.permission.Mode;
import com.study.subagent.Catalog;
import com.study.task.Manager;
import com.study.team.session.TeamSessionStore;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamAgentFactoryTest {
    @TempDir Path project;
    @Test void hookRuntimeBelongsToEachMemberAndContextUsesActualWorkspace() throws Exception {
        try (var tasks = new Manager(); var manager = new TeamManager(project.resolve("home"), project, null, tasks, null);
             var store = TeamSessionStore.create(project.resolve("sessions/member"), "fake")) {
            var created = manager.createTasks("session_a", "agent_lead", "goal", List.of(
                    new TeamRequests.TaskInput("work", "description", List.of("verified"), "alice")));
            var reservation = manager.reserveMember(new AgentInvocation("session_a", "agent_lead", false, project, Mode.DEFAULT),
                    created.teamName(), "alice");
            var member = new MemberState(reservation.agentId(), "alice", TeamRole.MEMBER, reservation.taskId(), "work",
                    store.directory().toString(), project.resolve("worktree").toString(), "branch", "general-purpose",
                    "DEFAULT", List.of("ReadFile", "SendMessage"), "fake", true, "READY", null);
            manager.memberReady(reservation, member);
            var parent = new Agent(new ScriptedClient(), new ToolRegistry());
            parent.hookRuntime().addReminders(List.of("lead only"));
            var factory = new TeamAgentFactory(manager);
            var definition = new Catalog().forkDefinition();
            var child = factory.build(parent, definition, member, store);
            var another = factory.build(parent, definition, member, store);
            child.hookRuntime().addReminders(List.of("member only"));
            assertEquals(List.of("member only"), child.hookRuntime().drainReminders());
            assertTrue(another.hookRuntime().drainReminders().isEmpty());
            assertEquals(List.of("lead only"), parent.hookRuntime().drainReminders());
            assertEquals(Path.of(member.worktreePath()), child.workspace());
            assertEquals(project, child.invocation().projectRoot());
            assertEquals(member.agentId(), child.invocation().agentId());
        }
    }
    @Test void toolHooksReceiveActualMemberIdentityAndWorkspace() throws Exception {
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null);
            var store=TeamSessionStore.create(project.resolve("session"),"fake")) {
            var created=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("work","d",List.of("ok"),"alice")));
            var reserved=manager.reserveMember(new AgentInvocation("session_a","agent_lead",false,project,Mode.DEFAULT),created.teamName(),"alice");
            var cwd=java.nio.file.Files.createDirectory(project.resolve("member-worktree"));
            var member=new MemberState(reserved.agentId(),"alice",TeamRole.MEMBER,reserved.taskId(),"work",store.directory().toString(),cwd.toString(),"branch","__fork__","DEFAULT",List.of("ReadFixture"),"fake",true,"READY",null);
            manager.memberReady(reserved,member);
            var rules=List.of(new com.study.hook.HookRule("member-pre",com.study.hook.Event.PRE_TOOL_USE,
                    Map.of("agent_id",member.agentId(),"team_id",created.teamId(),"member_name","alice","cwd",cwd.toString()),
                    new com.study.hook.Action.Prompt("matched actual member hook"),true,false,java.time.Duration.ofSeconds(1),"test"));
            var client=new ScriptedClient(List.of(new com.study.llm.StreamEvent.ToolCallComplete("read_a","ReadFixture","{}"),
                    new com.study.llm.StreamEvent.StreamEnd("tool_calls",0,0)),ScriptedClient.done("report"));
            var registry=new ToolRegistry();registry.register(new com.study.tool.Tool(){
                public String name(){return "ReadFixture";}public String description(){return "isolated read fixture";}
                public boolean readOnly(){return true;}public Map<String,Object> schema(){return com.study.tool.ToolSupport.objectSchema(Map.of());}
                public com.study.tool.ToolExecutionResult execute(Map<String,Object> args){return com.study.tool.ToolExecutionResult.ok("read");}
            });
            var parent=new Agent(client,registry,"test",com.study.permission.PermissionEngine.create(project,project.resolve("home")),null,"",null,null,List.of(),
                    new com.study.hook.HookEngine(rules,List.of(),null),new HookRuntime());
            var child=new TeamAgentFactory(manager).build(parent,new Catalog().forkDefinition(),member,store);
            var result=child.runUntilBoundary(store.conversation(),"work",new CancelToken(),Mode.DEFAULT,new com.study.team.runtime.TeamRunControl(()->0,()->0,ignored->{}));
            assertEquals(com.study.team.runtime.RunEnd.SUCCEEDED,result.end());
            assertTrue(client.requests.getLast().reminder().contains("matched actual member hook"));
            assertTrue(parent.hookRuntime().drainReminders().isEmpty());
        }
    }

}
