package com.study.team;
import com.study.task.Manager;
import com.study.team.mailbox.Mailbox;
import com.study.team.runtime.*;
import com.study.team.session.TeamSessionStore;
import com.study.team.tasks.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamCompletionDeliveryTest {
    @TempDir Path project;
    @Test void durableInboxRecoversALostWakeSignalWithoutIdleModelPolling() throws Exception {
        try (var tasks = new Manager(); var manager = new TeamManager(project.resolve("home"), project, null, tasks, null);
             var coordinator = new TeamCoordinator(manager, tasks)) {
            var created = manager.createTasks("session_a", "agent_lead", "goal", List.of(
                    new TeamRequests.TaskInput("work", "description", List.of("verified"), "alice")));
            String taskId = created.tasks().getFirst().taskId();
            bind(manager.repository(), created.teamId(), taskId);
            var member = manager.repository().read(created.teamId()).members().get("agent_a");
            var client = new ScriptedClient(ScriptedClient.done("work complete"), ScriptedClient.done("message handled"));
            var store = TeamSessionStore.create(project.resolve(".code-agent/sessions/session_b"), "fake");
            store.conversation().addUserMessage("work");
            var runner = coordinator.register(created.teamId(), member,
                    new com.study.agent.Agent(client, new com.study.tool.ToolRegistry()), store, com.study.permission.Mode.DEFAULT);
            coordinator.start("agent_a", new TaskKey(taskId, 1));
            assertTrue(runner.awaitStopped(5000));
            assertEquals(1, client.requests.size());
            coordinator.scan();
            assertEquals(1, client.requests.size());
            new Mailbox(manager.repository(), created.teamId()).write("agent_lead", "agent_a",
                    com.study.team.mailbox.MessageType.TEXT, "", "please explain", Map.of());
            assertEquals(1, client.requests.size()); // No in-memory publisher signal.
            coordinator.scan(); assertTrue(runner.awaitStopped(5000));
            assertEquals(2, client.requests.size());
            assertEquals(1, manager.repository().read(created.teamId()).outbox().size());
        }
    }
    @Test void resultAndOutboxSurviveReopenAndDeliveryIsIdempotent() throws Exception {
        String teamId;
        RunKey run;
        try (var tasks = new Manager(); var manager = new TeamManager(project.resolve("home"), project, null, tasks, null)) {
            var created = manager.createTasks("session_a", "agent_lead", "goal", List.of(
                    new TeamRequests.TaskInput("work", "description", List.of("verified"), "alice")));
            teamId = created.teamId();
            String taskId = created.tasks().getFirst().taskId();
            bind(manager.repository(), teamId, taskId);
            run = new RunKey("run_a", "agent_a", new TaskKey(taskId, 1), RunPurpose.TASK);
            assertFalse(manager.recordResult(teamId, run, RunEnd.WAITING_MESSAGE, "waiting", ""));
            assertTrue(manager.recordResult(teamId, run, RunEnd.SUCCEEDED, "files changed; tests passed; no pending issues", ""));
            assertFalse(manager.recordResult(teamId, run, RunEnd.SUCCEEDED, "duplicate", ""));
            var snapshot = manager.repository().read(teamId);
            assertEquals(Status.COMPLETED, snapshot.tasks().get(taskId).status());
            assertEquals(ReviewStatus.PENDING, snapshot.tasks().get(taskId).reviewStatus());
            assertEquals(1, snapshot.outbox().size());
        }
        try (var tasks = new Manager(); var manager = new TeamManager(project.resolve("home"), project, null, tasks, null);
             var lead = TeamSessionStore.create(project.resolve(".code-agent/sessions/session_a"), "fake")) {
            assertEquals(1, manager.dispatchPending(teamId));
            assertEquals(0, manager.dispatchPending(teamId));
            var mailbox = new Mailbox(manager.repository(), teamId);
            assertEquals(1, TeamSessionStore.consume(lead.conversation(), mailbox, "agent_lead").count());
            assertTrue(mailbox.readUnread("agent_lead").messages().isEmpty());
            assertFalse(manager.recordResult(teamId, new RunKey("run_message", "agent_a", run.task(), RunPurpose.MESSAGE),
                    RunEnd.SUCCEEDED, "reply", ""));
        }
    }
    static void bind(TeamRepository repository, String teamId, String taskId) throws Exception {
        repository.transact(teamId, before -> {
            var task = before.tasks().get(taskId);
            var tasks = new LinkedHashMap<>(before.tasks());
            tasks.put(taskId, new Task(taskId, task.title(), task.description(), "alice", Status.RUNNING, List.of(), List.of(),
                    task.createdAt(), task.updatedAt(), task.acceptanceCriteria(), new Assignment("alice", "agent_a"),
                    1, Review.pending(1), null, List.of(), List.of(), ""));
            var members = new LinkedHashMap<>(before.members());
            members.put("agent_a", new MemberState("agent_a", "alice", TeamRole.MEMBER, taskId, "work", "", "", "", "",
                    "default", List.of(), "fake", true, "READY", null));
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, tasks, before.outbox()), null);
        });
    }
}
