package com.study.task;

import com.study.agent.Agent;
import com.study.agent.Fork;
import com.study.compact.CompactRuntime;
import com.study.compact.SessionContext;
import com.study.conversation.ConversationManager;
import com.study.conversation.Message;
import com.study.hook.HookEngine;
import com.study.hook.HookRuntime;
import com.study.llm.*;
import com.study.permission.Mode;
import com.study.permission.PermissionEngine;
import com.study.session.SessionLoader;
import com.study.session.SessionWriter;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.Flow;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class BackgroundAgentCoordinatorTest {
    @TempDir Path workspace;

    @Test void newBackgroundAndRestoredForkUseSavedParentMappingAndKeepWorktreesIndependent() throws Exception {
        Path repo = Files.createDirectory(workspace.resolve("mapping-repo"));
        git(repo, "init"); git(repo, "config", "user.email", "test@example.com"); git(repo, "config", "user.name", "Test");
        Files.writeString(repo.resolve("file.txt"), "parent");
        Files.writeString(repo.resolve(".gitignore"), ".code-agent/\n");
        git(repo, "add", "file.txt", ".gitignore"); git(repo, "commit", "-m", "init");
        var worktrees = new com.study.worktree.WorktreeManager(repo);
        var fresh = worktrees.create("fresh-worker", "HEAD", false);
        var resumed = worktrees.create("resumed-worker", "HEAD", false);
        var session = SessionContext.create(repo);
        var firstClient = new WritingClient(repo.resolve("file.txt"), "fresh-change");
        try (var fixture = new Fixture(session, firstClient)) {
            fixture.parent.registry().register(new com.study.tool.WriteFileTool());
            var coordinator = new BackgroundAgentCoordinator(fixture.manager, worktrees);
            String id = coordinator.launch(new BackgroundAgentCoordinator.BackgroundLaunch(session, "spawn", fixture.parent,
                    "worker", "task", false, fresh.path(), fresh.name(), "general-purpose", "system",
                    List.of("WriteFile"), Mode.ACCEPT_EDITS, 5, false, List.of(Message.user("task"))));
            fixture.awaitDone(id);
            var saved = fixture.manager.get(id).orElseThrow().stored().record().metadata();
            assertEquals(2, saved.schemaVersion()); assertEquals(repo.toString(), saved.parentWorkspace());
            assertEquals("fresh-change", Files.readString(fresh.path().resolve("file.txt")));
            assertEquals("parent", Files.readString(resumed.path().resolve("file.txt")));
            coordinator.drainDeliveries(fixture.binding());
            assertTrue(fixture.conversation.getMessages().stream().anyMatch(m -> m.content().contains(fresh.path().toString())));
        }
        var metadata = new BackgroundAgentMetadata(2, "task_resumed_mapping", session.sessionId(), "spawn-fork", "worker",
                "fork-task", true, true, resumed.path().toString(), resumed.name(), "__fork__", "saved-system", List.of("WriteFile"),
                Mode.ACCEPT_EDITS, 5, false, "test-model", 1, repo.toString());
        seed(session, metadata, Fork.buildForkedMessages(List.of(Message.user("saved-parent-context")), "fork-task"), null);
        var secondClient = new WritingClient(repo.resolve("file.txt"), "resumed-change");
        try (var fixture = new Fixture(session, secondClient)) {
            fixture.parent.registry().register(new com.study.tool.WriteFileTool());
            var coordinator = new BackgroundAgentCoordinator(fixture.manager, new com.study.worktree.WorktreeManager(repo));
            Path otherCwd = Files.createDirectory(workspace.resolve("different-current-cwd"));
            var parent = new Agent(secondClient, fixture.parent.registry(), "test", fixture.parent.permissions(), null, "system", null,
                    null, List.of(), HookEngine.empty(), new HookRuntime(), 0, false, false, "", otherCwd, session.sessionId());
            var binding = new BackgroundAgentCoordinator.BackgroundSessionBinding(session, fixture.conversation, parent, fixture.errors::add);
            coordinator.restoreForSession(binding);
            fixture.awaitDone("task_resumed_mapping");
            assertEquals("resumed-change", Files.readString(resumed.path().resolve("file.txt")));
            assertEquals("fresh-change", Files.readString(fresh.path().resolve("file.txt")));
            assertTrue(secondClient.requests.getFirst().messages().stream().anyMatch(m -> m.content().equals("saved-parent-context")));
            coordinator.drainDeliveries(binding);
            assertTrue(fixture.errors.isEmpty(), fixture.errors.toString());
            assertFalse(Files.exists(session.sessionDir().resolve("subagents/task_resumed_mapping")));
            assertTrue(fixture.conversation.getMessages().stream().anyMatch(m -> m.content().contains(resumed.path().toString())));
        }
        assertEquals("parent", Files.readString(repo.resolve("file.txt")));
    }

    @Test void legacyWorktreeWithoutMappingIsRetainedAndNotExecuted() throws Exception {
        var session = SessionContext.create(workspace);
        var old = new BackgroundAgentMetadata(1, "task_old_tree", session.sessionId(), "spawn", "worker", "task", false,
                true, workspace.toString(), "legacy-tree", "general-purpose", "system", List.of(), Mode.DEFAULT, 5, false, "test-model", 1);
        seed(session, old, List.of(Message.user("task")), null);
        var client = new Client();
        try (var fixture = new Fixture(session, client)) {
            fixture.coordinator.restoreForSession(fixture.binding());
            assertTrue(client.requests.isEmpty());
            assertTrue(fixture.errors.stream().anyMatch(e -> e.contains("缺少父目录映射配置")));
            assertTrue(Files.isDirectory(session.sessionDir().resolve("subagents/task_old_tree")));
        }
    }

    private static final class WritingClient extends Client {
        private final Path inherited;
        private final String content;
        WritingClient(Path inherited, String content) { this.inherited = inherited; this.content = content; }
        @Override public LlmStream stream(Request request) {
            requests.add(request);
            if (requests.size() == 1) {
                try {
                    return new TestLlmStream(List.of(new StreamEvent.ToolCallComplete("write", "WriteFile",
                            new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("path", inherited.toString(), "content", content))),
                            new StreamEvent.StreamEnd("tool_calls", 0, 0)));
                } catch (Exception e) { throw new RuntimeException(e); }
            }
            return new TestLlmStream(List.of(new StreamEvent.TextDelta("report " + content), new StreamEvent.StreamEnd("stop", 0, 0)));
        }
    }

    private BackgroundAgentMetadata metadata(SessionContext session, String id, boolean fork, String directory) {
        return new BackgroundAgentMetadata(1, id, session.sessionId(), "parent-call", "worker", "original-task",
                fork, true, directory, "", "Explore", "saved-system", List.of("ReadFile"), Mode.DEFAULT,
                7, false, "test-model", 1);
    }

    private void seed(SessionContext session, BackgroundAgentMetadata metadata, List<Message> messages,
                      BackgroundAgentState state) throws Exception {
        try (var saved = new BackgroundAgentStore(session.sessionDir()).create(metadata, messages)) {
            if (state != null) saved.saveState(state);
        }
    }

    @Test void restoresUnknownToolResultAndPreservesIdentityConfigurationAndDirectory() throws Exception {
        var session = SessionContext.create(workspace);
        var initial = List.of(Message.user("original-task"),
                Message.assistantWithToolCalls("before", List.of(new ToolCall("call", "ReadFile", "{}"))));
        seed(session, metadata(session, "task_original", false, workspace.toString()), initial, null);
        var client = new Client();
        try (var fixture = new Fixture(session, client)) {
            fixture.coordinator.restoreForSession(fixture.binding());
            fixture.awaitDone("task_original");
            fixture.coordinator.restoreForSession(fixture.binding());
            assertEquals(1, client.requests.size());
            var request = client.requests.getFirst();
            assertEquals("saved-system", request.system().stable());
            assertTrue(request.system().environment().contains(workspace.toString()));
            assertEquals(1, request.messages().stream().filter(m -> m.content().equals("original-task")).count());
            assertTrue(request.messages().stream().flatMap(m -> m.toolResults().stream())
                    .anyMatch(r -> r.toolCallId().equals("call") && r.content().contains("部分执行")));
            assertTrue(fixture.errors.isEmpty(), fixture.errors.toString());
            assertEquals("task_original", fixture.manager.list().getFirst().id());
            assertFalse(Files.exists(session.sessionDir().resolve("subagents/task_original")));
            assertTrue(SessionLoader.load(session.sessionDir()).stream().anyMatch(m -> m.content().contains("child-report")));
        }
    }

    @Test void completeUnnotifiedTaskDeliversWithoutCallingModel() throws Exception {
        var session = SessionContext.create(workspace);
        var state = new BackgroundAgentState("COMPLETED", "saved-report", "", "end", 2);
        seed(session, metadata(session, "task_done", false, workspace.toString()), List.of(Message.user("task")), state);
        var client = new Client();
        try (var fixture = new Fixture(session, client)) {
            fixture.coordinator.restoreForSession(fixture.binding());
            assertTrue(client.requests.isEmpty());
            assertTrue(fixture.conversation.hasDelivery("task_done:end"));
            assertEquals(1, fixture.conversation.getMessages().stream().filter(m -> m.content().contains("saved-report")).count());
            assertFalse(Files.exists(session.sessionDir().resolve("subagents/task_done")));
        }
    }

    @Test void alreadyDeliveredTaskOnlyCleansUpEvenAfterParentCompaction() throws Exception {
        var session = SessionContext.create(workspace);
        seed(session, metadata(session, "task_done", false, workspace.toString()), List.of(Message.user("task")),
                new BackgroundAgentState("COMPLETED", "saved-report", "", "end", 2));
        try (var writer = SessionWriter.create(session.sessionDir(), "test-model")) {
            writer.appendDelivery(new com.study.session.BackgroundDelivery("task_done", "end", Message.user("saved-report")));
            writer.replace(List.of(Message.user("compressed")));
        }
        var client = new Client();
        try (var fixture = new Fixture(session, client)) {
            fixture.coordinator.restoreForSession(fixture.binding());
            assertEquals(List.of(Message.user("compressed")), fixture.conversation.getMessages());
            assertTrue(client.requests.isEmpty());
            assertFalse(Files.exists(session.sessionDir().resolve("subagents/task_done")));
        }
    }

    @Test void failedDeliveryPreservesReportUntilSafeBoundaryThenCleansUp() throws Exception {
        var session = SessionContext.create(workspace);
        seed(session, metadata(session, "task_done", false, workspace.toString()), List.of(Message.user("task")),
                new BackgroundAgentState("COMPLETED", "saved-report", "", "end", 2));
        try (var fixture = new Fixture(session, new Client())) {
            fixture.conversation.configureDelivery(delivery -> { throw new IllegalStateException("disk"); }, Set.of());
            fixture.coordinator.restoreForSession(fixture.binding());
            assertTrue(Files.exists(session.sessionDir().resolve("subagents/task_done")));
            assertFalse(fixture.conversation.hasDelivery("task_done:end"));
            fixture.configureDelivery();
            fixture.conversation.addAssistantWithToolCalls("", List.of(new ToolCall("pending", "ReadFile", "{}")));
            fixture.coordinator.drainDeliveries(fixture.binding());
            assertFalse(fixture.conversation.hasDelivery("task_done:end"));
            fixture.conversation.addToolResults(List.of(new ToolResult("pending", "ok", false)));
            fixture.coordinator.drainDeliveries(fixture.binding());
            fixture.coordinator.drainDeliveries(fixture.binding());
            assertTrue(fixture.conversation.hasDelivery("task_done:end"));
            assertFalse(Files.exists(session.sessionDir().resolve("subagents/task_done")));
        }
    }

    @Test void forkUsesFullSavedCopyAfterParentCompactsAndDoesNotRepeatTask() throws Exception {
        var session = SessionContext.create(workspace);
        var copy = Fork.buildForkedMessages(List.of(Message.user("parent-before"), Message.assistant("answer-before")), "original-task");
        seed(session, metadata(session, "task_fork", true, workspace.toString()), copy, null);
        try (var writer = SessionWriter.create(session.sessionDir(), "test-model")) {
            writer.append(Message.user("parent-before"));
            writer.replace(List.of(Message.user("parent-after-compaction")));
        }
        var client = new Client();
        try (var fixture = new Fixture(session, client)) {
            fixture.coordinator.restoreForSession(fixture.binding());
            fixture.awaitDone("task_fork");
            var messages = client.requests.getFirst().messages();
            assertTrue(messages.contains(Message.user("parent-before")));
            assertTrue(messages.contains(Message.assistant("answer-before")));
            assertFalse(messages.contains(Message.user("parent-after-compaction")));
            assertEquals(1, messages.stream().filter(m -> m.content().contains("original-task")).count());
        }
    }

    @Test void missingDirectoryAndBadMetadataAreVisibleAndRetained() throws Exception {
        var session = SessionContext.create(workspace);
        seed(session, metadata(session, "task_missing", false, workspace.resolve("missing").toString()), List.of(Message.user("task")), null);
        Files.createDirectory(session.sessionDir().resolve("subagents/bad"));
        Files.writeString(session.sessionDir().resolve("subagents/bad/metadata.json"), "{broken");
        var client = new Client();
        try (var fixture = new Fixture(session, client)) {
            fixture.coordinator.restoreForSession(fixture.binding());
            assertEquals(2, fixture.errors.size());
            assertTrue(client.requests.isEmpty());
            assertTrue(Files.isDirectory(session.sessionDir().resolve("subagents/task_missing")));
            assertTrue(Files.isDirectory(session.sessionDir().resolve("subagents/bad")));
        }
    }

    @Test void savedTaskAssociationRepairsParentLaunchWithoutCreatingNewIdentity() throws Exception {
        var session = SessionContext.create(workspace);
        seed(session, metadata(session, "task_original", false, workspace.toString()), List.of(Message.user("task")),
                new BackgroundAgentState("COMPLETED", "saved-report", "", "end", 2));
        try (var fixture = new Fixture(session, new Client())) {
            var calls = List.of(Message.assistantWithToolCalls("spawn", List.of(new ToolCall("parent-call", "Agent", "{}"))));
            var recovered = SessionLoader.recover(calls, fixture.coordinator.associations(session, fixture.errors::add));
            assertTrue(recovered.getLast().toolResults().getFirst().content().contains("task_original"));
            fixture.conversation.copyFrom(recovered);
            fixture.coordinator.restoreForSession(fixture.binding());
            assertEquals(1, fixture.manager.list().size());
            assertEquals("task_original", fixture.manager.list().getFirst().id());
        }
    }

    @Test void damagedChildLogKeepsAssociationAndDoesNotBlockOtherTasks() throws Exception {
        var session = SessionContext.create(workspace);
        seed(session, metadata(session, "task_a_broken", false, workspace.toString()), List.of(Message.user("broken")), null);
        var valid = metadata(session, "task_z_valid", false, workspace.toString());
        valid = new BackgroundAgentMetadata(valid.schemaVersion(), valid.agentId(), valid.parentSessionId(),
                "other-call", valid.name(), valid.task(), valid.fork(), valid.background(), valid.workspace(),
                valid.worktreeName(), valid.subagentType(), valid.systemPrompt(), valid.allowedTools(), valid.mode(),
                valid.maxTurns(), valid.dontAsk(), valid.model(), valid.createdAt());
        seed(session, valid, List.of(Message.user("valid")),
                new BackgroundAgentState("COMPLETED", "valid-report", "", "end", 2));
        var brokenDir = session.sessionDir().resolve("subagents/task_a_broken");
        Files.writeString(brokenDir.resolve("conversation.jsonl"), "broken");
        var client = new Client();
        try (var fixture = new Fixture(session, client)) {
            var associations = fixture.coordinator.associations(session, fixture.errors::add);
            assertTrue(associations.get("parent-call").contains("task_a_broken"));
            assertTrue(associations.get("parent-call").contains("UNKNOWN"));
            assertTrue(associations.get("other-call").contains("COMPLETED"));
            fixture.coordinator.restoreForSession(fixture.binding());
            assertTrue(Files.isDirectory(brokenDir));
            assertTrue(fixture.errors.stream().anyMatch(e -> e.contains("task_a_broken")));
            assertTrue(fixture.conversation.getMessages().stream().anyMatch(m -> m.content().contains("valid-report")));
            assertTrue(client.requests.isEmpty());
        }
    }

    @Test void taskAlreadyLockedIsNotStartedAndModelMismatchIsReported() throws Exception {
        var session = SessionContext.create(workspace);
        var store = new BackgroundAgentStore(session.sessionDir());
        try (var held = store.create(metadata(session, "task_locked", false, workspace.toString()), List.of(Message.user("task")));
             var fixture = new Fixture(session, new Client())) {
            fixture.coordinator.restoreForSession(fixture.binding());
            assertTrue(fixture.manager.list().isEmpty());
            assertFalse(fixture.errors.isEmpty());
        }
        var other = new Client() { @Override public String model() { return "other-model"; } };
        try (var fixture = new Fixture(session, other)) {
            fixture.coordinator.restoreForSession(fixture.binding());
            assertTrue(fixture.errors.stream().anyMatch(e -> e.contains("模型")));
            assertTrue(other.requests.isEmpty());
        }
    }

    @Test void repeatedRestoreWhileLiveDoesNotLaunchSecondWorker() throws Exception {
        var session = SessionContext.create(workspace);
        seed(session, metadata(session, "task_live", false, workspace.toString()), List.of(Message.user("task")), null);
        var client = new Client();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        client.before = request -> {
            entered.countDown();
            try { assertTrue(release.await(5, TimeUnit.SECONDS)); } catch (InterruptedException e) { throw new RuntimeException(e); }
        };
        try (var fixture = new Fixture(session, client)) {
            fixture.coordinator.restoreForSession(fixture.binding());
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                fixture.coordinator.restoreForSession(fixture.binding());
                assertEquals(1, client.requests.size());
            } finally { release.countDown(); }
            fixture.awaitDone("task_live");
        }
    }

    @Test void initializesBeforeExecutionAndFailureDoesNotLaunchUnrecordedTask() throws Exception {
        var session = SessionContext.create(workspace);
        var client = new Client();
        client.before = request -> {
            try {
                var records = new BackgroundAgentStore(session.sessionDir()).inspect(session.sessionDir());
                assertEquals(1, records.size());
                assertNull(records.getFirst().error());
                assertTrue(SessionLoader.load(records.getFirst().directory()).contains(Message.user("original-task")));
            } catch (IOException e) { throw new RuntimeException(e); }
        };
        try (var fixture = new Fixture(session, client)) {
            String id = fixture.coordinator.launch(new BackgroundAgentCoordinator.BackgroundLaunch(session, "parent-call",
                    fixture.parent, "worker", "original-task", false, workspace, "", "Explore", "saved-system",
                    List.of("ReadFile"), Mode.DEFAULT, 7, false, List.of(Message.user("original-task"))));
            fixture.awaitDone(id);
            assertTrue(fixture.manager.get(id).orElseThrow().stored().state().terminal());
            assertTrue(Files.isDirectory(session.sessionDir().resolve("subagents").resolve(id)));
        }
        var blockedSession = SessionContext.create(workspace);
        Files.writeString(blockedSession.sessionDir().resolve("subagents"), "block directory creation");
        var neverCalled = new Client();
        try (var fixture = new Fixture(blockedSession, neverCalled)) {
            assertThrows(IOException.class, () -> fixture.coordinator.launch(new BackgroundAgentCoordinator.BackgroundLaunch(
                    blockedSession, "parent-call", fixture.parent, "worker", "task", false, workspace, "", "Explore",
                    "saved-system", List.of(), Mode.DEFAULT, 7, false, List.of(Message.user("task")))));
            assertTrue(neverCalled.requests.isEmpty());
            assertTrue(fixture.manager.list().isEmpty());
        }
    }

    @Test void completionCannotBeDeliveredToAnotherParentSession() throws Exception {
        var session = SessionContext.create(workspace);
        seed(session, metadata(session, "task_done", false, workspace.toString()), List.of(Message.user("task")),
                new BackgroundAgentState("COMPLETED", "saved-report", "", "end", 2));
        try (var fixture = new Fixture(session, new Client())) {
            fixture.conversation.configureDelivery(delivery -> { throw new IllegalStateException("hold"); }, Set.of());
            fixture.coordinator.restoreForSession(fixture.binding());
            var other = SessionContext.create(workspace);
            var otherConversation = new ConversationManager();
            otherConversation.configureDelivery(delivery -> fail("wrong session"), Set.of());
            fixture.coordinator.drainDeliveries(new BackgroundAgentCoordinator.BackgroundSessionBinding(
                    other, otherConversation, fixture.parent, fixture.errors::add));
            assertTrue(otherConversation.getMessages().isEmpty());
            assertTrue(Files.exists(session.sessionDir().resolve("subagents/task_done")));
            fixture.configureDelivery();
            fixture.coordinator.drainDeliveries(fixture.binding());
            assertTrue(fixture.conversation.hasDelivery("task_done:end"));
        }
    }

    @Test void interruptedApprovalRequiresFreshApprovalAndNeverReplaysOldTool() throws Exception {
        var session = SessionContext.create(workspace);
        var original = metadata(session, "task_approval", false, workspace.toString());
        var configured = new BackgroundAgentMetadata(1, original.agentId(), original.parentSessionId(),
                original.parentToolCallId(), original.name(), original.task(), false, true, original.workspace(), "",
                "Explore", original.systemPrompt(), List.of("Bash"), Mode.DEFAULT, 7, false, original.model(), 1);
        seed(session, configured, List.of(Message.user("task"), Message.assistantWithToolCalls("old",
                        List.of(new ToolCall("old-call", "Bash", "{\"command\":\"echo old\"}")))),
                new BackgroundAgentState("WAITING_APPROVAL", "", "", null, 1));
        var client = new Client() {
            @Override public LlmStream stream(Request request) {
                requests.add(request);
                return new TestLlmStream(requests.size() == 1 ? List.of(
                        new StreamEvent.ToolCallComplete("new-call", "Bash", "{\"command\":\"echo new\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 1, 1))
                        : List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 1, 1)));
            }
        };
        try (var fixture = new Fixture(session, client)) {
            var executed = new java.util.concurrent.atomic.AtomicInteger();
            fixture.parent.registry().register(new com.study.tool.Tool() {
                public String name() { return "Bash"; }
                public String description() { return "test"; }
                public boolean readOnly() { return false; }
                public Map<String, Object> schema() { return Map.of("type", "object"); }
                public com.study.tool.ToolExecutionResult execute(Map<String, Object> args) {
                    executed.incrementAndGet(); return com.study.tool.ToolExecutionResult.ok("ok");
                }
            });
            var approvals = new LinkedBlockingQueue<String>();
            fixture.manager.subscribeApprovals().subscribe(new Flow.Subscriber<>() {
                public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
                public void onNext(String id) { approvals.add(id); }
                public void onError(Throwable error) { fail(error); }
                public void onComplete() {}
            });
            fixture.coordinator.restoreForSession(fixture.binding());
            assertEquals("task_approval", approvals.poll(5, TimeUnit.SECONDS));
            var task = fixture.manager.get("task_approval").orElseThrow();
            assertEquals(0, executed.get());
            assertEquals(Status.WAITING_APPROVAL, task.status());
            assertTrue(client.requests.getFirst().messages().stream().flatMap(m -> m.toolResults().stream())
                    .anyMatch(r -> r.toolCallId().equals("old-call") && r.content().contains("可能尚未执行")));
            assertTrue(fixture.manager.respondApproval(task.id(), task.pendingApproval().id(), com.study.permission.Outcome.ALLOW_ONCE));
            fixture.awaitDone("task_approval");
            assertEquals(1, executed.get());
        }
    }

    @Test void cleanupFailureKeepsDeliveredRecordAndRetriesWithoutDuplicateReport() throws Exception {
        var session = SessionContext.create(workspace);
        var original = metadata(session, "task_worktree", false, workspace.toString());
        var metadata = new BackgroundAgentMetadata(1, original.agentId(), original.parentSessionId(),
                original.parentToolCallId(), original.name(), original.task(), false, true, original.workspace(),
                "missing-manager", original.subagentType(), original.systemPrompt(), original.allowedTools(),
                original.mode(), original.maxTurns(), original.dontAsk(), original.model(), 1);
        seed(session, metadata, List.of(Message.user("task")), new BackgroundAgentState("COMPLETED", "report", "", "end", 2));
        try (var fixture = new Fixture(session, new Client())) {
            fixture.coordinator.restoreForSession(fixture.binding());
            fixture.coordinator.drainDeliveries(fixture.binding());
            assertTrue(fixture.conversation.hasDelivery("task_worktree:end"));
            assertTrue(Files.exists(session.sessionDir().resolve("subagents/task_worktree")));
            assertEquals(1, fixture.conversation.getMessages().stream().filter(m -> m.content().contains("Result: report")).count());
            assertFalse(fixture.errors.isEmpty());
        }
    }

    @Test void worktreeIsRetainedUntilDeliveryAndModifiedWorktreeIsKeptAfterward() throws Exception {
        Path repo = Files.createDirectory(workspace.resolve("repo"));
        git(repo, "init");
        git(repo, "config", "user.email", "test@example.com");
        git(repo, "config", "user.name", "Test");
        Files.writeString(repo.resolve("README.md"), "original");
        Files.writeString(repo.resolve(".gitignore"), ".code-agent/\n");
        git(repo, "add", "README.md", ".gitignore");
        git(repo, "commit", "-m", "init");
        var worktrees = new com.study.worktree.WorktreeManager(repo);
        var worktree = worktrees.create("recovery-worker", "HEAD", false);
        Files.writeString(worktree.path().resolve("README.md"), "child changed");
        var session = SessionContext.create(repo);
        var metadata = new BackgroundAgentMetadata(1, "task_worktree", session.sessionId(), "spawn", "worker", "task",
                false, true, worktree.path().toString(), worktree.name(), "Explore", "system", List.of(),
                Mode.DEFAULT, 5, false, "test-model", 1);
        seed(session, metadata, List.of(Message.user("task")), new BackgroundAgentState("COMPLETED", "report", "", "end", 2));
        try (var fixture = new Fixture(session, new Client())) {
            var coordinator = new BackgroundAgentCoordinator(fixture.manager, worktrees);
            fixture.conversation.configureDelivery(delivery -> { throw new IllegalStateException("disk"); }, Set.of());
            coordinator.restoreForSession(fixture.binding());
            assertTrue(Files.isDirectory(worktree.path()));
            assertTrue(Files.isDirectory(session.sessionDir().resolve("subagents/task_worktree")));
            fixture.configureDelivery();
            coordinator.drainDeliveries(fixture.binding());
            assertFalse(Files.exists(session.sessionDir().resolve("subagents/task_worktree")));
            assertEquals("child changed", Files.readString(worktree.path().resolve("README.md")));
            assertTrue(fixture.conversation.getMessages().stream().anyMatch(m -> m.content().contains(worktree.path().toString())));
        }
    }

    private static void git(Path cwd, String... args) throws Exception {
        var command = new java.util.ArrayList<String>();
        command.add("git"); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), output);
    }

    private final class Fixture implements AutoCloseable {
        final Manager manager = new Manager();
        final BackgroundAgentCoordinator coordinator = new BackgroundAgentCoordinator(manager, null);
        final ConversationManager conversation = new ConversationManager();
        final List<String> errors = new CopyOnWriteArrayList<>();
        final BlockingQueue<String> done = new LinkedBlockingQueue<>();
        final SessionContext session;
        final SessionWriter writer;
        final Agent parent;

        Fixture(SessionContext session, Client client) throws Exception {
            this.session = session;
            writer = SessionWriter.openForResume(session.sessionDir(), client.model());
            if (Files.size(session.sessionDir().resolve("conversation.jsonl")) == 0) writer.append(Message.user("parent"));
            var loaded = SessionLoader.inspectForResume(session.sessionDir());
            conversation.copyFrom(loaded.messages());
            configureDelivery();
            parent = new Agent(client, new ToolRegistry(), "test", PermissionEngine.create(workspace),
                    new CompactRuntime(session), "parent-system", null, null, List.of(), HookEngine.empty(), new HookRuntime());
            manager.subscribeDone().subscribe(new Flow.Subscriber<>() {
                @Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
                @Override public void onNext(String id) { done.add(id); }
                @Override public void onError(Throwable error) { errors.add(error.toString()); }
                @Override public void onComplete() {}
            });
        }

        void configureDelivery() throws IOException {
            conversation.configureDelivery(delivery -> {
                try { writer.appendDelivery(delivery); } catch (IOException e) { throw new RuntimeException(e); }
            }, SessionLoader.inspectForResume(session.sessionDir()).deliveredTaskIds());
        }
        BackgroundAgentCoordinator.BackgroundSessionBinding binding() {
            return new BackgroundAgentCoordinator.BackgroundSessionBinding(session, conversation, parent, errors::add);
        }
        void awaitDone(String id) throws Exception { assertEquals(id, done.poll(5, TimeUnit.SECONDS)); }
        @Override public void close() throws Exception { manager.close(); writer.close(); }
    }

    private static class Client implements LlmClient {
        final List<Request> requests = new CopyOnWriteArrayList<>();
        Consumer<Request> before = request -> {};
        @Override public LlmStream stream(Request request) {
            requests.add(request);
            before.accept(request);
            return new TestLlmStream(List.of(new StreamEvent.TextDelta("child-report"), new StreamEvent.StreamEnd("stop", 1, 1)));
        }
        @Override public String name() { return "test"; }
        @Override public String model() { return "test-model"; }
    }
}
