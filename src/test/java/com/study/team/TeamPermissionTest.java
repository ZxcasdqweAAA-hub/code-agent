package com.study.team;
import com.study.agent.*;
import com.study.permission.*;
import com.study.task.*;
import com.study.team.runtime.*;
import com.study.team.session.TeamSessionStore;
import com.study.tool.*;
import com.study.llm.StreamEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamPermissionTest {
    @TempDir Path project;
    static List<StreamEvent> edit() { return List.of(new StreamEvent.ToolCallComplete("edit_a", "WriteFile",
            "{\"path\":\"sample.txt\",\"content\":\"test\"}"), new StreamEvent.StreamEnd("tool_calls",0,0)); }
    @Test void controlledRunRequiresActualApprovalAndOldApprovalCannotApproveNextRun() throws Exception {
        var pending = new LinkedBlockingQueue<Map.Entry<String, PendingApproval>>();
        var effects = new AtomicInteger();
        var registry = new ToolRegistry();
        registry.register(new Tool() {
            public String name() { return "WriteFile"; } public String description() { return "test edit"; }
            public boolean readOnly() { return false; } public Map<String,Object> schema() { return ToolSupport.objectSchema(Map.of()); }
            public ToolExecutionResult execute(Map<String,Object> args) { effects.incrementAndGet(); return ToolExecutionResult.ok("edited"); }
        });
        var client = new ScriptedClient(edit(), ScriptedClient.done("first"), edit(), ScriptedClient.done("second"));
        var agent = new Agent(client, registry, "test", PermissionEngine.create(project, project.resolve("home")));
        var sequence = new AtomicLong();
        var control = new TeamRunControl(sequence::get, () -> 0, ignored -> {});
        try (var tasks = new Manager(); var store = TeamSessionStore.create(project.resolve("session"), "fake");
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            tasks.subscribeApprovals().subscribe(new Flow.Subscriber<>() {
                public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
                public void onNext(String id) { pending.add(Map.entry(id, tasks.get(id).orElseThrow().pendingApproval())); }
                public void onError(Throwable t) {} public void onComplete() {}
            });
            var first = executor.submit(() -> tasks.runControlled(ticket("run_a"), agent, store.conversation(), "work",
                    Mode.DEFAULT, control, new CancelToken()));
            var approval = pending.poll(5, TimeUnit.SECONDS); assertNotNull(approval);
            sequence.incrementAndGet(); // A new message cannot answer an approval request.
            assertFalse(first.isDone()); assertEquals(0, effects.get());
            assertTrue(tasks.respondApproval("run_a", approval.getValue().id(), Outcome.DENY_ONCE));
            first.get(5, TimeUnit.SECONDS); assertEquals(0, effects.get());
            var second = executor.submit(() -> tasks.runControlled(ticket("run_b"), agent, store.conversation(), "retry",
                    Mode.DEFAULT, control, new CancelToken()));
            var next = pending.poll(5, TimeUnit.SECONDS); assertNotNull(next);
            assertFalse(tasks.respondApproval("run_b", approval.getValue().id(), Outcome.ALLOW_ONCE));
            assertFalse(second.isDone());
            assertTrue(tasks.respondApproval("run_b", next.getValue().id(), Outcome.ALLOW_ONCE));
            second.get(5, TimeUnit.SECONDS); assertEquals(1, effects.get());
        }
    }
    static RunTicket ticket(String id) { return new RunTicket(new RunKey(id, "agent_a", new TaskKey("task_a",1), RunPurpose.TASK),0,0); }
    @Test void configuredRoleAndCurrentModeCanOnlyRestrictSavedPermissionCeiling() {
        var definition = new com.study.subagent.Definition("role", "", List.of(), List.of(), "inherit", 5,
                "bypassPermissions", true, true, "", "", com.study.subagent.Source.BUILTIN, "");
        assertEquals(Mode.PLAN, TeamAgentFactory.effectiveMode(Mode.PLAN, definition));
        assertEquals(Mode.DEFAULT, TeamAgentFactory.effectiveMode(Mode.DEFAULT, definition));
        assertEquals(Mode.DEFAULT, TeamAgentFactory.stricter(Mode.ACCEPT_EDITS, Mode.DEFAULT));
    }
    @Test void stoppingAControlledApprovalDisablesTheMemberBeforeCancellation() throws Exception {
        var approvalIds=new LinkedBlockingQueue<String>();var effects=new AtomicInteger();var registry=new ToolRegistry();
        registry.register(new Tool() {
            public String name(){return "WriteFile";}public String description(){return "isolated edit fixture";}
            public boolean readOnly(){return false;}public Map<String,Object> schema(){return ToolSupport.objectSchema(Map.of());}
            public ToolExecutionResult execute(Map<String,Object> args){effects.incrementAndGet();return ToolExecutionResult.ok("fixture");}
        });
        try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
            var created=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("work","d",List.of("ok"),"alice")));
            String task=created.tasks().getFirst().taskId();TeamCompletionDeliveryTest.bind(manager.repository(),created.teamId(),task);
            tasks.subscribeApprovals().subscribe(new Flow.Subscriber<>() {
                public void onSubscribe(Flow.Subscription subscription){subscription.request(Long.MAX_VALUE);}
                public void onNext(String id){approvalIds.add(id);}public void onError(Throwable error){}public void onComplete(){}
            });
            var member=manager.repository().read(created.teamId()).members().get("agent_a");
            var store=TeamSessionStore.create(project.resolve(".code-agent/sessions/member"),"fake");store.conversation().addUserMessage("work");
            var agent=new Agent(new ScriptedClient(edit()),registry,"test",PermissionEngine.create(project,project.resolve("home")));
            var runner=manager.coordinator().register(created.teamId(),member,agent,store,Mode.DEFAULT);
            runner.startPreparedTask();String run=approvalIds.poll(5,TimeUnit.SECONDS);assertNotNull(run);
            String oldApproval=tasks.get(run).orElseThrow().pendingApproval().id();
            assertTrue(tasks.stop(run));
            assertFalse(manager.repository().read(created.teamId()).members().get("agent_a").enabled());
            assertTrue(runner.awaitStopped(5000));assertEquals(0,effects.get());
            assertFalse(tasks.respondApproval(run,oldApproval,Outcome.ALLOW_ONCE));
            runner.signal(1);assertFalse(runner.isBusy());
        }
    }

}
