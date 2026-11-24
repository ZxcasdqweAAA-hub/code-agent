package com.study.tui;
import com.study.agent.AgentInvocation;
import com.study.config.ProviderConfig;
import com.study.permission.*;
import com.study.task.Manager;
import com.study.team.*;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamLeadWakeTest {
    @TempDir Path project;
    @Test void durableLeadMessageContinuesOriginalSessionWithoutSyntheticUserInstruction() throws Exception {
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
            var provider=new ProviderConfig();provider.setName("test");provider.setProtocol("openai");provider.setBaseUrl("http://127.0.0.1:1");
            provider.setApiKey("test");provider.setModel("fake");provider.setContextWindow(100000);
            var model=new CodeAgentModel(List.of(provider),"system",new ToolRegistry(),PermissionEngine.create(project,project.resolve("home")),
                    null,project,null,null,null,null,com.study.hook.HookEngine.empty(),new com.study.hook.HookRuntime(),tasks,null,manager);
            var client=new ScriptedClient(ScriptedClient.done("initial response"),ScriptedClient.done("message handled"));
            var field=CodeAgentModel.class.getDeclaredField("client");field.setAccessible(true);field.set(model,client);
            try(model) {
                var io=new FakeCliIo();model.submitLine("initial user request",io);
                String session=model.sessionId();
                String leadId="agent_"+UUID.nameUUIDFromBytes(session.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-","");
                var caller=new AgentInvocation(session,leadId,false,project,Mode.DEFAULT);
                var created=manager.createTasks(session,leadId,"goal",List.of(new TeamRequests.TaskInput("work","d",List.of("ok"),"")));
                var wakes=new LinkedBlockingQueue<TeamUiEvent>();model.attachTeamEvents(wakes::offer,io);
                manager.send(caller,"lead","please inspect the result",null);manager.coordinator().scan();
                var wake=(TeamUiEvent.TeamWake)wakes.poll(5,TimeUnit.SECONDS);assertNotNull(wake);assertTrue(model.canTeamWake(wake));
                assertFalse(model.canTeamWake(new TeamUiEvent.TeamWake("other",created.teamId(),leadId)));
                model.runTeamWake(wake,io);assertEquals(session,model.sessionId());assertEquals(2,client.requests.size());
                var next=client.requests.getLast();assertTrue(next.messages().stream().anyMatch(m->m.content().contains("please inspect the result")));
                assertEquals(2,next.messages().stream().filter(m->m.role().equals("user")).count());
                assertTrue(next.reminder().contains(created.teamId()));assertFalse(model.canTeamWake(wake));
            }
        }
    }
}
