package com.study.agent;

import com.study.conversation.ConversationManager;
import com.study.llm.LlmClient;
import com.study.llm.Request;
import com.study.llm.StreamEvent;
import com.study.permission.PermissionEngine;
import com.study.subagent.Catalog;
import com.study.task.Manager;
import com.study.task.Status;
import com.study.tool.ToolExecutionResult;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentToolTest {
    @TempDir
    Path tempDir;

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void worktreeSubagentMapsInheritedAbsolutePathAndReturnsItsLocation(boolean fork) throws Exception {
        Path repo = java.nio.file.Files.createDirectory(tempDir.resolve("repo"));
        git(repo, "init"); git(repo, "config", "user.email", "test@example.com"); git(repo, "config", "user.name", "Test");
        java.nio.file.Files.writeString(repo.resolve("file.txt"), "parent");
        java.nio.file.Files.writeString(repo.resolve(".gitignore"), ".code-agent/\n");
        git(repo, "add", "file.txt", ".gitignore"); git(repo, "commit", "-m", "init");
        var worktrees = new com.study.worktree.WorktreeManager(repo);
        var requests = new java.util.ArrayList<Request>();
        LlmClient client = new LlmClient() {
            public String name() { return "test"; } public String model() { return "test"; }
            public com.study.llm.LlmStream stream(Request request) {
                requests.add(request);
                try {
                    if (requests.size() == 1) return new com.study.llm.TestLlmStream(List.of(
                            new StreamEvent.ToolCallComplete("write", "WriteFile", new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                                    Map.of("path", repo.resolve("file.txt").toString(), "content", "child"))),
                            new StreamEvent.StreamEnd("tool_calls", 0, 0)));
                    return new com.study.llm.TestLlmStream(List.of(new StreamEvent.TextDelta("child done"), new StreamEvent.StreamEnd("stop", 0, 0)));
                } catch (Exception e) { throw new RuntimeException(e); }
            }
        };
        var registry = ToolRegistry.createDefault();
        Agent parent = new Agent(client, registry, "test", PermissionEngine.create(repo), com.study.compact.CompactRuntime.create(repo), "system", null,
                null, List.of(), com.study.hook.HookEngine.empty(), new com.study.hook.HookRuntime(), 0, false, false, "", repo, "");
        try (var manager = new Manager()) {
            var done = new java.util.concurrent.CountDownLatch(1);
            manager.subscribeDone().subscribe(new java.util.concurrent.Flow.Subscriber<>() {
                public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
                public void onNext(String id) { done.countDown(); }
                public void onError(Throwable error) {} public void onComplete() {}
            });
            var tool = new AgentTool(Catalog.load(repo), manager, true, repo, worktrees);
            var result = tool.execute(new AgentTool.Context(parent, new ConversationManager(), new CancelToken(), false,
                            com.study.permission.Mode.ACCEPT_EDITS, null, "spawn"),
                    Map.of("prompt", "edit", "description", "edit", "subagent_type", fork ? "fork" : "general-purpose", "isolation", "worktree"));
            assertFalse(result.error(), result.content());
            if (fork) {
                assertTrue(done.await(5, TimeUnit.SECONDS));
                var task = manager.list().getFirst();
                assertEquals(Status.COMPLETED, task.status());
                assertTrue(task.stored().record().metadata().fork());
                assertEquals(repo.toString(), task.stored().record().metadata().parentWorkspace());
            } else assertTrue(result.content().contains("Worktree 保留"));
            assertEquals("parent", java.nio.file.Files.readString(repo.resolve("file.txt")));
            Path target = Path.of(new com.fasterxml.jackson.databind.ObjectMapper().readTree(requests.get(1).messages().stream()
                    .flatMap(m -> m.toolCalls().stream()).findFirst().orElseThrow().arguments()).path("path").asText());
            // History retains the inherited input; the result identifies the effective file.
            assertEquals(repo.resolve("file.txt"), target);
            String actualResult = requests.get(1).messages().stream().flatMap(m -> m.toolResults().stream()).findFirst().orElseThrow().content();
            try (var dirs = java.nio.file.Files.list(repo.resolve(".code-agent/worktrees"))) {
                Path child = dirs.findFirst().orElseThrow();
                assertEquals("child", java.nio.file.Files.readString(child.resolve("file.txt")));
                assertTrue(actualResult.contains(child.resolve("file.txt").toString()));
                if (fork) assertEquals(child.toString(), new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.content()).path("worktree").asText());
                else assertTrue(result.content().contains(child.toString()));
            }
            String notice = requests.getFirst().messages().stream().map(com.study.conversation.Message::content).collect(java.util.stream.Collectors.joining("\n"));
            assertTrue(notice.contains("path 参数会自动"));
            assertTrue(notice.contains("命令文本中的绝对路径不会自动改写"));
        }
    }

    private static void git(Path cwd, String... args) throws Exception {
        var command = new java.util.ArrayList<String>(); command.add("git"); command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(cwd.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), output);
    }

    @Test
    void descriptionListsSubagentsAndForkMode() {
        try (Manager manager = new Manager()) {
        AgentTool tool = new AgentTool(Catalog.load(tempDir), manager, true, tempDir);

        String description = tool.description();

        assertTrue(description.contains("subagent_type options"));
        assertTrue(description.contains("Explore"));
        assertTrue(description.contains("fork"));
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) tool.schema().get("properties");
        @SuppressWarnings("unchecked")
        Map<String, Object> subagentType = (Map<String, Object>) properties.get("subagent_type");
        @SuppressWarnings("unchecked")
        List<String> enumValues = (List<String>) subagentType.get("enum");
        assertTrue(enumValues.contains("fork"));
        assertTrue(enumValues.contains("Explore"));
        assertTrue(String.valueOf(subagentType.get("description")).contains("Read-only code exploration"));
        assertTrue(String.valueOf(subagentType.get("description")).contains("isolation argument"));
        @SuppressWarnings("unchecked")
        Map<String, Object> isolation = (Map<String, Object>) properties.get("isolation");
        assertEquals(List.of("workspace", "worktree"), isolation.get("enum"));
        @SuppressWarnings("unchecked")
        List<String> required = (List<String>) tool.schema().get("required");
        assertTrue(required.contains("isolation"));
        assertFalse(properties.containsKey("model"));
        }
    }

    @Test
    void runsKnownSubagentInline() {
        FakeClient client = new FakeClient("child ok");
        Agent parent = new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir),
                null, "parent system");
        try (Manager manager = new Manager()) {
        AgentTool tool = new AgentTool(Catalog.load(tempDir), manager, true, tempDir);
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("parent");

        ToolExecutionResult result = tool.execute(new AgentTool.Context(parent, conversation, new CancelToken(), false),
                Map.of("prompt", "inspect", "description", "inspect", "subagent_type", "Explore"));

        assertEquals(false, result.error());
        assertEquals("child ok", result.content());
        assertTrue(client.lastRequest.system().stable().contains("Changed files:"));
        assertTrue(client.lastRequest.system().stable().contains("Completed work"));
        assertTrue(client.lastRequest.system().stable().contains("Remaining work"));
        }
    }

    @Test
    void launchesBackgroundTask() throws Exception {
        FakeClient client = new FakeClient("background ok");
        Agent parent = new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir),
                com.study.compact.CompactRuntime.create(tempDir), "parent system");
        try (Manager manager = new Manager()) {
        AgentTool tool = new AgentTool(Catalog.load(tempDir), manager, true, tempDir);

        ToolExecutionResult result = tool.execute(new AgentTool.Context(parent, new ConversationManager(), new CancelToken(), false,
                        com.study.permission.Mode.DEFAULT, null, "parent-call"),
                Map.of("prompt", "inspect", "description", "inspect", "subagent_type", "Explore", "run_in_background", true));

        assertEquals(false, result.error());
        assertTrue(result.content().contains("async_launched"));
        for (int i = 0; i < 20 && manager.list().getFirst().status() == Status.RUNNING; i++) {
            Thread.sleep(50);
        }
        assertEquals(Status.COMPLETED, manager.list().getFirst().status());
        assertEquals("background ok", manager.list().getFirst().result());
        }
    }

    @Test
    void forkUsesInheritedPermissionMode() {
        try (Manager manager = new Manager()) {
        AgentTool tool = new AgentTool(Catalog.load(tempDir), manager, true, tempDir);
        assertEquals(com.study.permission.Mode.ACCEPT_EDITS,
                tool.resolveMode(com.study.permission.Mode.ACCEPT_EDITS,
                        new Catalog().forkDefinition().permissionMode()));
        }
    }

    @Test
    void rejectsNestedSubagent() {
        Agent parent = new Agent(new FakeClient("nope"), ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir),
                null, "parent system");
        try (Manager manager = new Manager()) {
        AgentTool tool = new AgentTool(Catalog.load(tempDir), manager, true, tempDir);

        ToolExecutionResult result = tool.execute(new AgentTool.Context(parent, new ConversationManager(), new CancelToken(), true),
                Map.of("prompt", "inspect", "description", "inspect"));

        assertEquals(true, result.error());
        assertTrue(result.content().contains("subagent cannot spawn Agent"));
        }
    }

    private static final class FakeClient implements LlmClient {
        private final String text;
        private Request lastRequest;

        private FakeClient(String text) {
            this.text = text;
        }

        @Override
        public com.study.llm.LlmStream stream(Request request) {
            BlockingQueue<StreamEvent> queue = new LinkedBlockingQueue<>();
            lastRequest = request;
            queue.add(new StreamEvent.TextDelta(text));
            queue.add(new StreamEvent.StreamEnd("stop", 0, 0));
            return new com.study.llm.TestLlmStream(queue);
        }

        @Override
        public String name() {
            return "fake";
        }

        @Override
        public String model() {
            return "fake-model";
        }
    }
}
