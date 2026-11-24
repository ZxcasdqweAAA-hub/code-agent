package com.study.agent;
import com.study.permission.*;
import com.study.task.Manager;
import com.study.team.*;
import com.study.team.tasks.*;
import com.study.team.tools.*;
import com.study.team.session.TeamSessionStore;
import com.study.tool.*;
import com.study.llm.StreamEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamContextRefreshTest {
    @TempDir Path project;
    static List<StreamEvent> call(String id,String name,String args) { return List.of(new StreamEvent.ToolCallComplete(id,name,args),new StreamEvent.StreamEnd("tool_calls",0,0)); }
    @Test void creatingAndFinishingWithinOneRunRefreshesNextRequest() throws Exception {
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null);
            var store=TeamSessionStore.create(project.resolve("session"),"fake")) {
            var registry=new ToolRegistry();
            registry.register(new TaskCreateTool(manager)); registry.register(new TaskUpdateTool(manager)); registry.register(new SendMessageTool(manager));
            var client=new ScriptedClient(call("create","TaskCreate","{\"goal\":\"synthetic test team\",\"tasks\":[{\"title\":\"synthetic task\",\"description\":\"test only\",\"acceptanceCriteria\":[\"fixture checked\"]}]}"),
                    call("fixture","SyntheticFixture","{}"),call("finish","TaskUpdate","{\"action\":\"finish_team\",\"report\":\"synthetic test complete\",\"evidence\":[\"isolated fixture check\"]}"),ScriptedClient.done("ordinary response"));
            var parent=new Agent(client,registry,"test",PermissionEngine.create(project,project.resolve("home")),null,"",null,null,List.of(),
                    com.study.hook.HookEngine.empty(),new com.study.hook.HookRuntime(),0,false,false,"",project,"session_a");
            parent.configureTeamRuntime(manager); parent.setApprovalHandler((request,cancel)->Outcome.ALLOW_ONCE);
            registry.register(new Tool() {
                public String name(){return "SyntheticFixture";} public String description(){return "Isolated test fixture";}
                public boolean readOnly(){return false;} public boolean isSystem(){return true;}
                public Map<String,Object> schema(){return ToolSupport.objectSchema(Map.of());}
                public ToolExecutionResult execute(Map<String,Object> args) {
                    try {
                        var binding=manager.binding(parent.invocation());
                        manager.repository().transact(binding.teamId(),before->{
                            var task=before.tasks().values().iterator().next();
                            var completed=new Task(task.id(),task.title(),task.description(),"",Status.COMPLETED,List.of(),List.of(),1,1,
                                    task.acceptanceCriteria(),task.assignment(),1,new Review(1,ReviewStatus.PASSED,"synthetic fixture checked",List.of("fixture evidence"),binding.agentId(),1),null,List.of(),List.of(),"");
                            return new TeamMutation.Change<>(new TeamSnapshot(before.team(),before.members(),Map.of(task.id(),completed),before.outbox()),null);
                        });
                        return ToolExecutionResult.ok("synthetic fixture ready");
                    }catch(Exception e){throw new IllegalStateException(e);}
                }
            });
            var outcome=parent.runUntilBoundary(store.conversation(),"run synthetic lifecycle",new CancelToken(),Mode.DEFAULT,
                    new com.study.team.runtime.TeamRunControl(()->0,()->0,ignored->{}));
            assertEquals(com.study.team.runtime.RunEnd.SUCCEEDED,outcome.end(),outcome.error()); assertEquals(4,client.requests.size());
            assertFalse(names(client.requests.getFirst()).contains("TaskUpdate"));
            assertTrue(names(client.requests.get(1)).contains("TaskUpdate"));
            assertTrue(client.requests.get(1).reminder().contains("synthetic test team"));
            assertTrue(client.requests.get(1).system().stable().contains("Lead"));
            assertFalse(names(client.requests.getLast()).contains("TaskUpdate"));
            assertFalse(client.requests.getLast().reminder().contains("synthetic test team"));
        }
    }
    static Set<String> names(com.study.llm.Request request){var result=new HashSet<String>();request.tools().forEach(t->result.add(String.valueOf(t.get("name"))));return result;}
}
