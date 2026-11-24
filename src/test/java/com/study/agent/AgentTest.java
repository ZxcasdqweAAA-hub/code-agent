package com.study.agent;

import com.study.conversation.ConversationManager;
import com.study.compact.CompactRuntime;
import com.study.hook.HookEngine;
import com.study.hook.HookRuntime;
import com.study.llm.LlmClient;
import com.study.llm.Request;
import com.study.llm.StreamEvent;
import com.study.llm.Usage;
import com.study.permission.Outcome;
import com.study.permission.Mode;
import com.study.permission.PermissionEngine;
import com.study.prompt.Reminder;
import com.study.skills.ActiveSkills;
import com.study.skills.Catalog;
import com.study.tool.LoadSkillTool;
import com.study.tool.Tool;
import com.study.tool.ToolExecutionResult;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentTest {
    @Test
    void waitsTenMinutesBetweenEventsAndReportsStreamTimeout() throws Exception {
        for (boolean finishNormally : List.of(false, true)) {
            var waits = new ArrayList<Long>();
            var queue = new LinkedBlockingQueue<StreamEvent>() {
                @Override public StreamEvent poll(long timeout, TimeUnit unit) {
                    waits.add(unit.toSeconds(timeout));
                    return super.poll();
                }
            };
            queue.add(new StreamEvent.ReasoningDelta("still thinking"));
            if (finishNormally) {
                queue.add(new StreamEvent.TextDelta("done"));
                queue.add(new StreamEvent.StreamEnd("stop", 0, 0));
            }
            var stream = new com.study.llm.TestLlmStream(queue);
            LlmClient client = new LlmClient() {
                public com.study.llm.LlmStream stream(Request request) { return stream; }
                public String name() { return "fake"; }
                public String model() { return "fake"; }
            };
            var conversation = new ConversationManager();
            var result = terminal(drainUntilDone(new Agent(client, new ToolRegistry(), "test",
                    PermissionEngine.create(tempDir)).run(conversation)));
            assertEquals(finishNormally ? TurnStatus.SUCCEEDED : TurnStatus.FAILED, result.status());
            assertEquals(finishNormally ? List.of(600L, 600L, 600L) : List.of(600L, 600L), waits);
            if (finishNormally) {
                assertEquals("still thinking", conversation.getMessages().getLast().reasoningContent());
            } else {
                assertTrue(stream.isCancelled());
                assertTrue(result.reason().contains("600"), result.reason());
                assertTrue(result.reason().contains("未收到事件"), result.reason());
                assertFalse(result.reason().contains("Subagent"));
                assertTrue(conversation.getMessages().isEmpty());
            }
        }
    }

    @Test
    void savesReasoningOnToolCallsAndFinalAnswerWithoutDisplayingIt() throws Exception {
        var client = new FakeClient(List.of(
                List.of(new StreamEvent.ReasoningDelta(" keep\n"), new StreamEvent.ReasoningDelta("this "),
                        new StreamEvent.TextDelta("checking"),
                        new StreamEvent.ToolCallComplete("call", "Read", "{}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.ReasoningDelta("final reasoning"), new StreamEvent.TextDelta("done"),
                        new StreamEvent.StreamEnd("stop", 0, 0))));
        var registry = new ToolRegistry();
        registry.register(new TestTool("Read", true, () -> {}));
        var conversation = new ConversationManager();
        conversation.addUserMessage("task");
        var agent = new Agent(client, registry, "test", PermissionEngine.create(tempDir));
        var events = drainUntilDone(agent.run(conversation));
        assertEquals(TurnStatus.SUCCEEDED, terminal(events).status());
        var assistants = conversation.getMessages().stream().filter(m -> "assistant".equals(m.role())).toList();
        assertEquals(2, assistants.size());
        assertEquals(" keep\nthis ", assistants.getFirst().reasoningContent());
        assertEquals("final reasoning", assistants.getLast().reasoningContent());
        assertEquals(" keep\nthis ", client.requests.get(1).messages().get(1).reasoningContent());
        assertEquals("checkingdone", events.stream().filter(AgentEvent.Text.class::isInstance)
                .map(AgentEvent.Text.class::cast).map(AgentEvent.Text::delta).collect(java.util.stream.Collectors.joining()));
    }

    @Test
    void distinguishesAbsentAndEmptyReasoningAndDiscardsFailedResponse() throws Exception {
        for (var script : List.of(
                List.<StreamEvent>of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0)),
                List.<StreamEvent>of(new StreamEvent.ReasoningDelta(""), new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0)),
                List.<StreamEvent>of(new StreamEvent.ReasoningDelta("unfinished"), new StreamEvent.TextDelta("partial"), new StreamEvent.Error("network")))) {
            var conversation = new ConversationManager();
            var agent = new Agent(new FakeClient(List.of(script)), new ToolRegistry(), "test", PermissionEngine.create(tempDir));
            var events = drainUntilDone(agent.run(conversation));
            if (script.getLast() instanceof StreamEvent.Error) {
                assertEquals(TurnStatus.FAILED, terminal(events).status());
                assertTrue(conversation.getMessages().isEmpty());
            } else {
                assertEquals(TurnStatus.SUCCEEDED, terminal(events).status());
                assertEquals(script.getFirst() instanceof StreamEvent.ReasoningDelta ? "" : null,
                        conversation.getMessages().getLast().reasoningContent());
            }
        }
    }

    @Test
    void mappedFileToolsUseChildTargetsAndKeepOriginalHistoryAndReadRecords() throws Exception {
        Path parent = Files.createDirectory(tempDir.resolve("parent"));
        Path child = Files.createDirectories(parent.resolve(".code-agent/worktrees/child"));
        Path inherited = parent.resolve("sample.txt");
        Files.writeString(inherited, "parent-original");
        Files.writeString(child.resolve("sample.txt"), "child-original");
        String literal = parent.resolve("literal-path").toString();
        var scripts = new ArrayList<List<StreamEvent>>();
        scripts.add(fileCall("read", "ReadFile", Map.of("path", inherited.toString())));
        scripts.add(fileCall("grep", "Grep", Map.of("path", parent.toString(), "pattern", "child-original")));
        scripts.add(fileCall("glob", "Glob", Map.of("path", parent.toString(), "pattern", "*.txt")));
        scripts.add(fileCall("edit", "EditFile", Map.of("path", inherited.toString(), "old_string", "child-original", "new_string", literal)));
        scripts.add(fileCall("write", "WriteFile", Map.of("path", parent.resolve("new/file.txt").toString(), "content", literal)));
        scripts.add(List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0)));
        var client = new FakeClient(scripts);
        var runtime = CompactRuntime.create(child);
        var agent = mappedAgent(client, ToolRegistry.createDefault(), parent, child, runtime, HookEngine.empty());
        var conversation = new ConversationManager();
        conversation.addUserMessage("update child");
        assertEquals(TurnStatus.SUCCEEDED, terminal(drainUntilDone(agent.run(conversation, Mode.ACCEPT_EDITS, new CancelToken()))).status());
        assertEquals("parent-original", Files.readString(inherited));
        assertFalse(Files.exists(parent.resolve("new/file.txt")));
        assertEquals(literal, Files.readString(child.resolve("sample.txt")));
        assertEquals(literal, Files.readString(child.resolve("new/file.txt")));
        var results = conversation.getMessages().stream().flatMap(m -> m.toolResults().stream()).toList();
        assertEquals(5, results.size());
        assertTrue(results.stream().noneMatch(com.study.llm.ToolResult::error), results.toString());
        assertTrue(results.get(0).content().contains("child-original"));
        assertTrue(results.get(1).content().contains(child.resolve("sample.txt").toString()));
        assertTrue(results.get(2).content().contains(child.resolve("sample.txt").toString()));
        var original = conversation.getMessages().stream().flatMap(m -> m.toolCalls().stream()).filter(c -> c.id().equals("read")).findFirst().orElseThrow();
        assertEquals(inherited.toString(), new com.fasterxml.jackson.databind.ObjectMapper().readTree(original.arguments()).path("path").asText());
        assertEquals(List.of(child.resolve("sample.txt")), runtime.recentFileReferences().stream().map(CompactRuntime.FileReference::path).toList());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> agent.configureWorktreePathMapping(parent));
    }

    @Test
    void mappedApprovalAndHooksSeeActualTargetWithoutRelaxingPermissions() throws Exception {
        Path parent = Files.createDirectory(tempDir.resolve("approval-parent"));
        Path child = Files.createDirectory(tempDir.resolve("approval-child"));
        Path original = parent.resolve("file.txt"), target = child.resolve("file.txt");
        var hooks = new HookEngine(List.of(
                new com.study.hook.HookRule("pre", com.study.hook.Event.PRE_TOOL_USE, Map.of("tool_input.path", target.toString()),
                        new com.study.hook.Action.Prompt("mapped-pre"), false, false, java.time.Duration.ofSeconds(1), "test"),
                new com.study.hook.HookRule("post", com.study.hook.Event.POST_TOOL_USE, Map.of("tool_input.path", target.toString()),
                        new com.study.hook.Action.Prompt("mapped-post"), false, false, java.time.Duration.ofSeconds(1), "test")), List.of(), null);
        for (Mode mode : List.of(Mode.DEFAULT, Mode.PLAN, Mode.ACCEPT_EDITS)) {
            Files.deleteIfExists(target);
            var client = new FakeClient(List.of(fileCall("write", "WriteFile", Map.of("path", original.toString(), "content", "child")),
                    List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
            var agent = mappedAgent(client, ToolRegistry.createDefault(), parent, child, null, hooks);
            AtomicInteger approvals = new AtomicInteger();
            agent.setApprovalHandler((request, cancel) -> {
                try { assertEquals(target.toString(), new com.fasterxml.jackson.databind.ObjectMapper().readTree(request.arguments()).path("path").asText()); }
                catch (Exception e) { throw new AssertionError(e); }
                approvals.incrementAndGet();
                return Outcome.DENY_ONCE;
            });
            var conversation = new ConversationManager(); conversation.addUserMessage("write");
            drainUntilDone(agent.run(conversation, mode, new CancelToken()));
            assertEquals(mode == Mode.DEFAULT ? 1 : 0, approvals.get());
            assertEquals(mode == Mode.ACCEPT_EDITS, Files.exists(target));
            assertFalse(Files.exists(original));
            assertTrue(client.requests.getLast().reminder().contains("mapped-pre"));
            if (mode == Mode.ACCEPT_EDITS) assertTrue(client.requests.getLast().reminder().contains("mapped-post"));
        }
        var outside = tempDir.resolve("external.txt");
        var client = new FakeClient(List.of(fileCall("outside", "WriteFile", Map.of("path", outside.toString(), "content", "no")),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
        var agent = mappedAgent(client, ToolRegistry.createDefault(), parent, child, null, HookEngine.empty());
        AtomicInteger approvals = new AtomicInteger();
        agent.setApprovalHandler((request, cancel) -> { approvals.incrementAndGet(); return Outcome.DENY_ONCE; });
        var conversation = new ConversationManager(); conversation.addUserMessage("outside");
        drainUntilDone(agent.run(conversation, Mode.ACCEPT_EDITS, new CancelToken()));
        assertEquals(1, approvals.get()); assertFalse(Files.exists(outside));
    }

    @Test
    void mappingIsExplicitAndDoesNotChangeCustomToolsOrMalformedArguments() throws Exception {
        Path parent = Files.createDirectory(tempDir.resolve("explicit-parent"));
        Path child = Files.createDirectory(tempDir.resolve("explicit-child"));
        var idle = new FakeClient(List.of());
        var main = new Agent(idle, new ToolRegistry());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> main.configureWorktreePathMapping(parent));
        var teamAgent = mappedAgent(idle, new ToolRegistry(), parent, child, null, HookEngine.empty());
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> teamAgent.setTeamContext(new com.study.team.TeamContext(null, null, null, null, null, null)));
        var teamFirst = new Agent(idle, new ToolRegistry(), "dev", PermissionEngine.create(parent), null, "", null,
                null, List.of(), HookEngine.empty(), new HookRuntime(), 0, false, true, "test", child, "");
        teamFirst.setTeamContext(new com.study.team.TeamContext(null, null, null, null, null, null));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> teamFirst.configureWorktreePathMapping(parent));
        // A custom tool merely sharing the name must not acquire built-in mapping semantics.
        var registry = new ToolRegistry();
        var seen = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        registry.register(new Tool() {
            public String name() { return "ReadFile"; } public String description() { return "custom"; }
            public Map<String, Object> schema() { return Map.of(); } public boolean readOnly() { return true; }
            public ToolExecutionResult execute(Map<String, Object> args) { seen.set(args); return ToolExecutionResult.ok("custom"); }
        });
        String original = parent.resolve("file.txt").toString();
        var client = new FakeClient(List.of(fileCall("read", "ReadFile", Map.of("path", original)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
        var conversation = new ConversationManager(); conversation.addUserMessage("custom");
        var agent = mappedAgent(client, registry, parent, child, null, HookEngine.empty());
        drainUntilDone(agent.run(conversation, Mode.BYPASS_PERMISSIONS, new CancelToken()));
        assertEquals(original, seen.get().get("path"));
        var malformed = new FakeClient(List.of(List.of(
                new StreamEvent.ToolCallComplete("number", "ReadFile", "{\"path\":123}"),
                new StreamEvent.ToolCallComplete("missing", "ReadFile", "{}"),
                new StreamEvent.ToolCallComplete("bad", "ReadFile", "{"), new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
        var invalid = new ConversationManager(); invalid.addUserMessage("invalid");
        drainUntilDone(mappedAgent(malformed, ToolRegistry.createDefault(), parent, child, null, HookEngine.empty()).run(invalid, Mode.BYPASS_PERMISSIONS, new CancelToken()));
        assertEquals(3, invalid.getMessages().stream().flatMap(m -> m.toolResults().stream()).filter(com.study.llm.ToolResult::error).count());
    }

    private Agent mappedAgent(LlmClient client, ToolRegistry registry, Path parent, Path child, CompactRuntime runtime, HookEngine hooks) {
        var agent = new Agent(client, registry, "dev", PermissionEngine.create(parent), runtime, "system", null,
                null, List.of(), hooks, new HookRuntime(), 0, false, true, "test", child, "");
        agent.configureWorktreePathMapping(parent);
        return agent;
    }

    @Test
    void mainWorkspaceSubagentAndDirectToolsKeepAbsolutePathsUnchanged() throws Exception {
        Path parent = Files.createDirectory(tempDir.resolve("unmapped-parent"));
        Path child = Files.createDirectory(tempDir.resolve("unmapped-child"));
        Path inherited = parent.resolve("file.txt");
        Files.writeString(inherited, "parent-content"); Files.writeString(child.resolve("file.txt"), "child-content");
        for (boolean subagent : List.of(false, true)) {
            var client = new FakeClient(List.of(fileCall("read", "ReadFile", Map.of("path", inherited.toString())),
                    List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
            var agent = new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(parent), null, "system", null,
                    null, List.of(), HookEngine.empty(), new HookRuntime(), 0, false, subagent, "test", child, "");
            var conversation = new ConversationManager(); conversation.addUserMessage("read");
            drainUntilDone(agent.run(conversation, Mode.BYPASS_PERMISSIONS, new CancelToken()));
            assertTrue(conversation.getMessages().stream().flatMap(m -> m.toolResults().stream()).anyMatch(r -> r.content().contains("parent-content")));
        }
        var direct = new com.study.tool.ReadFileTool().execute(com.study.tool.ToolContext.withCwd(child), Map.of("path", inherited.toString()));
        assertFalse(direct.error()); assertTrue(direct.content().contains("parent-content"));
    }

    @Test
    void mappedSubagentBashKeepsCommandTextAndUsesChildCwd() throws Exception {
        Path parent = Files.createDirectory(tempDir.resolve("bash-parent"));
        Path child = Files.createDirectory(tempDir.resolve("bash-child"));
        String command = "echo \"" + parent.resolve("literal.txt") + "\"";
        var capturedCwd = new java.util.concurrent.atomic.AtomicReference<Path>();
        var capturedCommand = new java.util.concurrent.atomic.AtomicReference<String>();
        var registry = new ToolRegistry();
        registry.register(new com.study.tool.BashTool() {
            @Override public ToolExecutionResult execute(com.study.tool.ToolContext context, Map<String, Object> args, CancelToken cancel) {
                capturedCwd.set(context.resolvePath("")); capturedCommand.set((String) args.get("command"));
                return ToolExecutionResult.ok("captured without executing");
            }
        });
        var client = new FakeClient(List.of(fileCall("bash", "Bash", Map.of("command", command)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
        var conversation = new ConversationManager(); conversation.addUserMessage("capture");
        drainUntilDone(mappedAgent(client, registry, parent, child, null, HookEngine.empty()).run(conversation, Mode.BYPASS_PERMISSIONS, new CancelToken()));
        assertEquals(child, capturedCwd.get()); assertEquals(command, capturedCommand.get());
    }

    @Test
    void mappingChangesOnlyPathAndLeavesSearchAndReplacementTextIntact() throws Exception {
        Path parent = Files.createDirectory(tempDir.resolve("literal-parent"));
        Path child = Files.createDirectory(tempDir.resolve("literal-child"));
        String literal = parent.resolve("literal").toString();
        String replacement = parent.resolve("replacement").toString();
        Files.writeString(child.resolve("text.txt"), literal);
        var client = new FakeClient(List.of(
                fileCall("grep", "Grep", Map.of("path", parent.toString(), "pattern", java.util.regex.Pattern.quote(literal))),
                fileCall("edit", "EditFile", Map.of("path", parent.resolve("text.txt").toString(), "old_string", literal, "new_string", replacement)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
        var conversation = new ConversationManager(); conversation.addUserMessage("literal");
        drainUntilDone(mappedAgent(client, ToolRegistry.createDefault(), parent, child, null, HookEngine.empty()).run(conversation, Mode.ACCEPT_EDITS, new CancelToken()));
        var results = conversation.getMessages().stream().flatMap(m -> m.toolResults().stream()).toList();
        assertTrue(results.stream().noneMatch(com.study.llm.ToolResult::error), results.toString());
        assertTrue(results.getFirst().content().contains(literal));
        assertEquals(replacement, Files.readString(child.resolve("text.txt")));
        assertFalse(Files.exists(parent.resolve("text.txt")));
        var captured = new java.util.concurrent.atomic.AtomicReference<Map<String, Object>>();
        var registry = new ToolRegistry();
        registry.register(new com.study.tool.GlobTool() {
            @Override public ToolExecutionResult execute(com.study.tool.ToolContext context, Map<String, Object> args) {
                captured.set(args); return ToolExecutionResult.ok("captured");
            }
        });
        var globClient = new FakeClient(List.of(fileCall("glob", "Glob", Map.of("path", parent.toString(), "pattern", literal)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
        var globConversation = new ConversationManager(); globConversation.addUserMessage("pattern");
        drainUntilDone(mappedAgent(globClient, registry, parent, child, null, HookEngine.empty()).run(globConversation, Mode.ACCEPT_EDITS, new CancelToken()));
        assertEquals(child.toString(), captured.get().get("path")); assertEquals(literal, captured.get().get("pattern"));
    }

    private List<StreamEvent> fileCall(String id, String name, Map<String, Object> args) throws Exception {
        return List.of(new StreamEvent.ToolCallComplete(id, name, new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(args)),
                new StreamEvent.StreamEnd("tool_calls", 0, 0));
    }

    @Test
    void completedResultIsDurableWhileAnotherToolIsStillBlocked() throws Exception {
        CountDownLatch firstSaved = new CountDownLatch(1);
        CountDownLatch releaseSlow = new CountDownLatch(1);
        var client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("fast", "Fast", "{}"),
                        new StreamEvent.ToolCallComplete("slow", "Slow", "{}"), new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))));
        var registry = new ToolRegistry();
        registry.register(new TestTool("Fast", true, () -> {}));
        registry.register(new TestTool("Slow", true, () -> releaseSlow.await(5, TimeUnit.SECONDS)));
        try (var writer = com.study.session.SessionWriter.create(tempDir, "test")) {
            var conversation = new ConversationManager(message -> {
                try { writer.append(message); } catch (java.io.IOException e) {
                    throw new com.study.conversation.ConversationPersistenceException("disk", e);
                }
                if (message.toolResults().stream().anyMatch(r -> r.toolCallId().equals("fast"))) firstSaved.countDown();
            }, null);
            conversation.addUserMessage("task");
            var events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir))
                    .run(conversation, Mode.BYPASS_PERMISSIONS, new CancelToken());
            try {
                assertTrue(firstSaved.await(5, TimeUnit.SECONDS));
                String log = Files.readString(tempDir.resolve("conversation.jsonl"));
                assertTrue(log.contains("\"toolCallId\":\"fast\""));
                assertFalse(log.contains("\"toolCallId\":\"slow\""));
            } finally { releaseSlow.countDown(); }
            assertEquals(TurnStatus.SUCCEEDED, terminal(drainUntilDone(events)).status());
            assertEquals(2, conversation.getMessages().stream().flatMap(m -> m.toolResults().stream()).count());
        }
    }

    @Test
    void toolResultPersistenceFailureStopsBeforeNextModelRequest() throws Exception {
        var client = new FakeClient(List.of(List.of(new StreamEvent.ToolCallComplete("a", "ReadFile", "{}"),
                new StreamEvent.StreamEnd("tool_calls", 0, 0))));
        var conversation = new ConversationManager(message -> {
            if (!message.toolResults().isEmpty()) throw new com.study.conversation.ConversationPersistenceException("disk", new java.io.IOException());
        }, null);
        conversation.addUserMessage("task");
        var registry = new ToolRegistry();
        registry.register(new TestTool("ReadFile", true, () -> {}));
        var events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.BYPASS_PERMISSIONS, new CancelToken());
        assertEquals(TurnStatus.FAILED, terminal(drainUntilDone(events)).status());
        assertEquals(1, client.requests.size());
        assertEquals(2, conversation.size());
    }

    @TempDir
    Path tempDir;

    @Test
    void grepPageThenReadFileBeyond2000ReachesNextModelRequest() throws Exception {
        Path file = tempDir.resolve("source.txt");
        String content = java.util.stream.IntStream.rangeClosed(1, 3200)
                .mapToObj(i -> i == 10 || i == 3001 ? "needle_" + i : "line_" + i)
                .collect(java.util.stream.Collectors.joining("\n"));
        Files.writeString(file, content);
        String path = jsonPath(file);
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("grep-1", "Grep", "{\"path\":\"" + path + "\",\"pattern\":\"needle\",\"limit\":1}"), new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.ToolCallComplete("grep-2", "Grep", "{\"path\":\"" + path + "\",\"pattern\":\"needle\",\"offset\":1,\"limit\":1}"), new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.ToolCallComplete("read-1", "ReadFile", "{\"path\":\"" + path + "\",\"offset\":3000,\"limit\":2}"), new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 100, 10))));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("find needle and read code");
        var collected = drainUntilDone(new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken()), Outcome.ALLOW_ONCE);
        assertEquals(TurnStatus.SUCCEEDED, terminal(collected).status());
        var first = client.requests.get(1).messages().stream().flatMap(m -> m.toolResults().stream())
                .filter(r -> r.toolCallId().equals("grep-1")).findFirst().orElseThrow();
        assertTrue(first.content().contains("\"has_more\":true"));
        assertFalse(first.content().contains("[truncated]"));
        var second = client.requests.get(2).messages().stream().flatMap(m -> m.toolResults().stream())
                .filter(r -> r.toolCallId().equals("grep-2")).findFirst().orElseThrow();
        assertTrue(second.content().contains(":3001:needle_3001"));
        var read = client.requests.get(3).messages().stream().flatMap(m -> m.toolResults().stream())
                .filter(r -> r.toolCallId().equals("read-1")).findFirst().orElseThrow();
        assertTrue(read.content().contains("3001\tneedle_3001"));
        assertTrue(read.content().contains("3002\tline_3002"));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void realLargeBashResultRemainsFullForMultipleRequestsUntilTurnEnds() throws Exception {
        String command = "powershell -NoProfile -Command \"[Console]::Write(('x' * 90000) + 'BASH_FULL_TAIL')\"";
        String args = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("command", command));
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("bash-large", "Bash", args), new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.ToolCallComplete("glob-small", "Glob", "{\"path\":\"" + jsonPath(tempDir) + "\",\"pattern\":\"*.txt\"}"), new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 100, 10))));
        List<com.study.conversation.Message> persisted = new ArrayList<>();
        ConversationManager conversation = new ConversationManager(persisted::add, null);
        conversation.addUserMessage("run large command");
        CompactRuntime runtime = CompactRuntime.create(tempDir);
        var collected = drainUntilDone(new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken()), Outcome.ALLOW_ONCE);
        assertEquals(TurnStatus.SUCCEEDED, terminal(collected).status());
        for (int request : List.of(1, 2)) {
            var result = client.requests.get(request).messages().stream().flatMap(m -> m.toolResults().stream())
                    .filter(r -> r.toolCallId().equals("bash-large")).findFirst().orElseThrow();
            assertTrue(result.content().endsWith("BASH_FULL_TAIL"));
            assertFalse(result.content().contains("[tool result compacted]"));
        }
        var compact = persisted.stream().flatMap(m -> m.toolResults().stream()).filter(r -> r.toolCallId().equals("bash-large")).findFirst().orElseThrow();
        assertTrue(compact.content().contains("[tool result compacted]"));
        assertTrue(compact.content().contains("工具结果过长"));
        assertTrue(conversation.getMessages().stream().flatMap(m -> m.toolResults().stream())
                .filter(r -> r.toolCallId().equals("bash-large")).allMatch(r -> r.content().equals(compact.content())));
        Path saved = Path.of(compact.content().lines().filter(s -> s.startsWith("saved to: ")).findFirst().orElseThrow().substring(10));
        assertTrue(Files.readString(saved).endsWith("BASH_FULL_TAIL"));
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.WINDOWS)
    void cancellingRunningBashReachesProcessAndPreservesOutput() throws Exception {
        Path marker = tempDir.resolve("bash-running.txt");
        String command = "powershell -NoProfile -Command \"[Console]::WriteLine('AGENT_READY'); [Console]::Out.Flush(); "
                + "[IO.File]::WriteAllText('" + marker + "', $PID.ToString()); Start-Sleep 120\"";
        String args = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(Map.of("command", command));
        FakeClient client = new FakeClient(List.of(List.of(new StreamEvent.ToolCallComplete("bash-cancel", "Bash", args),
                new StreamEvent.StreamEnd("tool_calls", 100, 10))));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("run command");
        CancelToken cancel = new CancelToken();
        var events = new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, cancel);
        Thread canceller = Thread.ofVirtual().start(() -> {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            try {
                while ((!Files.exists(marker) || Files.size(marker) == 0) && System.nanoTime() < deadline) Thread.sleep(10);
                cancel.cancel();
            } catch (Exception e) { cancel.cancel(); }
        });
        try {
            var collected = drainUntilDone(events, Outcome.ALLOW_ONCE);
            assertEquals(TurnStatus.CANCELLED, terminal(collected).status());
            var result = conversation.getMessages().stream().flatMap(m -> m.toolResults().stream()).findFirst().orElseThrow();
            assertTrue(result.error());
            assertTrue(result.content().contains("命令已取消"), result.content());
            assertTrue(result.content().contains("AGENT_READY"), result.content());
            long pid = Long.parseLong(Files.readString(marker));
            assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        } finally { cancel.cancel(); canceller.join(10000); }
    }

    @Test
    void cancellingBlockedModelStreamRollsBackAndFinishesOnce() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addAssistantMessage("stable history");
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("current request");
        com.study.llm.TestLlmStream blocked = new com.study.llm.TestLlmStream(List.of());
        var streamEntered = new java.util.concurrent.CountDownLatch(1);
        LlmClient client = new LlmClient() {
            @Override
            public com.study.llm.LlmStream stream(Request request) {
                streamEntered.countDown();
                return blocked;
            }

            @Override
            public String name() {
                return "blocked";
            }

            @Override
            public String model() {
                return "blocked-model";
            }
        };
        CancelToken cancel = new CancelToken();
        BlockingQueue<AgentEvent> queue = new Agent(client, new ToolRegistry(), "dev",
                PermissionEngine.create(tempDir), null)
                .run(conversation, Mode.DEFAULT, cancel, checkpoint);
        AgentEvent first = queue.poll(5, TimeUnit.SECONDS);
        assertTrue(first instanceof AgentEvent.Iter);

        assertTrue(streamEntered.await(5, TimeUnit.SECONDS));
        cancel.cancel();
        List<AgentEvent> events = new ArrayList<>();
        events.add(first);
        while (events.stream().noneMatch(AgentEvent.Finished.class::isInstance)) {
            AgentEvent event = queue.poll(2, TimeUnit.SECONDS);
            if (event == null) {
                throw new AssertionError("Timed out waiting for cancellation");
            }
            events.add(event);
        }

        assertTrue(blocked.isCancelled());
        assertTrue(blocked.isClosed());
        assertEquals(checkpoint.messagesBeforeTurn(), conversation.getMessages());
        assertTrue(events.stream().anyMatch(AgentEvent.TurnRolledBack.class::isInstance));
        assertEquals(TurnStatus.CANCELLED, terminal(events).status());
        assertEquals(0, queue.size());
    }

    @Test
    void runsMultipleToolRoundsUntilFinalAnswer() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("read file");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("call-1", "ReadFile", "{\"path\":\"pom.xml\"}"), new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, ToolRegistry.createDefault()).run(conversation, Mode.DEFAULT, new CancelToken());
        List<AgentEvent> collected = drainUntilDone(events);

        assertTrue(collected.stream().anyMatch(event -> event instanceof AgentEvent.Iter iter && iter.value() == 1));
        assertTrue(collected.stream().anyMatch(event -> event instanceof AgentEvent.Iter iter && iter.value() == 2));
        assertTrue(collected.stream().anyMatch(event -> event instanceof AgentEvent.Tool tool && tool.event().phase() == Phase.START));
        assertTrue(collected.stream().anyMatch(event -> event instanceof AgentEvent.Tool tool && tool.event().phase() == Phase.END));
        assertTrue(collected.stream().anyMatch(event -> event instanceof AgentEvent.Text text && text.delta().contains("done")));
        assertEquals("assistant", conversation.getMessages().get(conversation.getMessages().size() - 1).role());
        assertEquals("done", conversation.getMessages().get(conversation.getMessages().size() - 1).content());
    }

    @Test
    void stopsAfterUnknownToolRunLimit() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("unknown");
        FakeClient client = new FakeClient(List.of(), true);

        BlockingQueue<AgentEvent> events = new Agent(client, ToolRegistry.createDefault()).run(conversation, Mode.DEFAULT, new CancelToken());
        List<AgentEvent> collected = drainUntilDone(events, Outcome.DENY_ONCE);

        assertEquals(Agent.MAX_UNKNOWN_RUN, client.calls);
        assertTrue(collected.stream().anyMatch(event -> event instanceof AgentEvent.Notice notice
                && notice.message().equals(Agent.NOTICE_UNKNOWN_TOOLS)));
        assertEquals("assistant", conversation.lastRole().orElseThrow());
    }

    @Test
    void planModeSendsReadOnlyToolsAndReminder() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("plan");
        FakeClient client = new FakeClient(List.of(List.of(new StreamEvent.TextDelta("plan"), new StreamEvent.StreamEnd("stop", 0, 0))));

        BlockingQueue<AgentEvent> events = new Agent(client, ToolRegistry.createDefault()).run(conversation, Mode.PLAN, new CancelToken());
        drainUntilDone(events);

        assertTrue(client.lastRequest.system().stable().contains("Code Agent"));
        assertTrue(client.lastRequest.system().environment().contains("Working directory"));
        assertTrue(client.lastRequest.reminder().contains("<system-reminder>"));
        assertTrue(client.lastRequest.reminder().contains(Reminder.PLAN_REMINDER_FULL));
        assertTrue(client.lastTools.stream().allMatch(tool -> List.of("ReadFile", "Glob", "Grep", "ToolSearch").contains(tool.get("name"))));
    }

    @Test
    void forwardsCacheUsage() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("usage");
        FakeClient client = new FakeClient(List.of(List.of(
                new StreamEvent.UsageEvent(new Usage(10, 5, 3, 7)),
                new StreamEvent.TextDelta("ok"),
                new StreamEvent.StreamEnd("stop", 0, 0)
        )));

        BlockingQueue<AgentEvent> events = new Agent(client, ToolRegistry.createDefault()).run(conversation, Mode.DEFAULT, new CancelToken());
        List<AgentEvent> collected = drainUntilDone(events);

        AgentEvent.UsageReport usage = collected.stream()
                .filter(AgentEvent.UsageReport.class::isInstance)
                .map(AgentEvent.UsageReport.class::cast)
                .findFirst()
                .orElseThrow();
        assertEquals(10, usage.inputTokens());
        assertEquals(5, usage.outputTokens());
        assertEquals(3, usage.cacheWrite());
        assertEquals(7, usage.cacheRead());
    }

    @Test
    void readOnlyToolsRunConcurrentlyBeforeWriteTools() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("batch");
        FakeClient client = new FakeClient(List.of(
                List.of(
                        new StreamEvent.ToolCallComplete("ro-1", "Readonly", "{}"),
                        new StreamEvent.ToolCallComplete("ro-2", "Readonly", "{}"),
                        new StreamEvent.ToolCallComplete("rw", "Writey", "{}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("ok"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));
        ToolRegistry registry = new ToolRegistry();
        CountDownLatch bothStarted = new CountDownLatch(2);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger completedReads = new AtomicInteger();
        AtomicInteger writesStartedAfterReads = new AtomicInteger();
        registry.register(new TestTool("Readonly", true, () -> {
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            bothStarted.countDown();
            bothStarted.await(2, TimeUnit.SECONDS);
            running.decrementAndGet();
            completedReads.incrementAndGet();
        }));
        registry.register(new TestTool("Writey", false, () -> {
            if (completedReads.get() == 2) {
                writesStartedAfterReads.incrementAndGet();
            }
        }));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir)).run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events, Outcome.ALLOW_ONCE);

        assertTrue(peak.get() >= 2);
        assertEquals(1, writesStartedAfterReads.get());
    }

    @Test
    void successfulToolSearchRefreshesDefinitionsForNextRound() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.study.tool.ToolSearchTool(registry));
        registry.register(new DeferredTestTool("DeferredExample", true));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("load deferred tool");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("search-1", "ToolSearch",
                                "{\"query\":\"select:DeferredExample\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("loaded"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events, Outcome.ALLOW_ONCE);

        assertFalse(toolNames(client.toolsByRequest.get(0)).contains("DeferredExample"));
        assertTrue(toolNames(client.toolsByRequest.get(1)).contains("DeferredExample"));
    }

    @Test
    void failedToolSearchDoesNotRefreshDefinitions() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new RegisteringResultTool("ToolSearch", true, registry,
                new TestTool("AddedAfterFailure", true, () -> { }),
                ToolExecutionResult.error("search failed")));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("failed search");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("search-failed", "ToolSearch", "{}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("handled"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events, Outcome.ALLOW_ONCE);

        assertTrue(registry.names().contains("AddedAfterFailure"));
        assertFalse(toolNames(client.toolsByRequest.get(1)).contains("AddedAfterFailure"));
    }

    @Test
    void successfulToolSearchInMixedBatchRefreshesDefinitions() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new TestTool("Readonly", true, () -> { }));
        registry.register(new com.study.tool.ToolSearchTool(registry));
        registry.register(new DeferredTestTool("MixedDeferred", true));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("mixed batch");
        FakeClient client = new FakeClient(List.of(
                List.of(
                        new StreamEvent.ToolCallComplete("read-1", "Readonly", "{}"),
                        new StreamEvent.ToolCallComplete("search-1", "ToolSearch",
                                "{\"query\":\"select:MixedDeferred\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("loaded"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events, Outcome.ALLOW_ONCE);

        assertTrue(toolNames(client.toolsByRequest.get(1)).contains("MixedDeferred"));
    }

    @Test
    void refreshedDefinitionsKeepPlanModeReadOnlyFilter() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.study.tool.ToolSearchTool(registry));
        registry.register(new DeferredTestTool("PlanRead", true));
        registry.register(new DeferredTestTool("PlanWrite", false));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("plan search");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("search-plan", "ToolSearch",
                                "{\"query\":\"select:PlanRead,PlanWrite\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("planned"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.PLAN, new CancelToken());
        drainUntilDone(events, Outcome.ALLOW_ONCE);

        assertTrue(toolNames(client.toolsByRequest.get(1)).contains("PlanRead"));
        assertFalse(toolNames(client.toolsByRequest.get(1)).contains("PlanWrite"));
    }

    @Test
    void refreshedDefinitionsKeepSubagentAllowedToolFilter() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.study.tool.ToolSearchTool(registry));
        registry.register(new DeferredTestTool("AllowedDeferred", true));
        registry.register(new DeferredTestTool("BlockedDeferred", true));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("subagent search");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("search-subagent", "ToolSearch",
                                "{\"query\":\"select:AllowedDeferred,BlockedDeferred\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("filtered"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));
        Agent agent = new Agent(client, registry, "dev", PermissionEngine.create(tempDir), null, "", null,
                null, List.of("ToolSearch", "AllowedDeferred"), HookEngine.empty(), new HookRuntime(),
                0, true, true);

        BlockingQueue<AgentEvent> events = agent.run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events);

        assertTrue(toolNames(client.toolsByRequest.get(1)).contains("AllowedDeferred"));
        assertFalse(toolNames(client.toolsByRequest.get(1)).contains("BlockedDeferred"));
    }

    @Test
    void toolSearchWithoutMatchesKeepsSameToolSet() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new com.study.tool.ToolSearchTool(registry));
        registry.register(new DeferredTestTool("StillDeferred", true));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("search missing tool");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("search-missing", "ToolSearch",
                                "{\"query\":\"select:Missing\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("none"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events, Outcome.ALLOW_ONCE);

        assertEquals(toolNames(client.toolsByRequest.get(0)), toolNames(client.toolsByRequest.get(1)));
        assertFalse(toolNames(client.toolsByRequest.get(1)).contains("StillDeferred"));
    }

    @Test
    void asksBeforeWriteToolAndContinuesWhenAllowed() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("write");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("write-1", "WriteFile",
                        "{\"path\":\"" + jsonPath(tempDir.resolve("out.txt")) + "\",\"content\":\"hello\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("wrote"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken());
        List<AgentEvent> collected = drainUntilDone(events, Outcome.ALLOW_ONCE);

        assertTrue(collected.stream().anyMatch(event -> event instanceof AgentEvent.Approval));
        assertTrue(collected.stream().anyMatch(event -> event instanceof AgentEvent.Text text && text.delta().contains("wrote")));
    }

    @Test
    void denialIsReturnedAsToolResult() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("write");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("write-1", "WriteFile",
                        "{\"path\":\"" + jsonPath(tempDir.resolve("out.txt")) + "\",\"content\":\"hello\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("denied handled"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events, Outcome.DENY_ONCE);

        assertTrue(conversation.getMessages().stream()
                .flatMap(message -> message.toolResults().stream())
                .anyMatch(result -> result.error() && result.content().contains("Permission denied by user")));
    }

    @Test
    void blacklistDenialDoesNotAskUser() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("danger");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("bash-1", "Bash", "{\"command\":\"git reset --hard HEAD\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("safe"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, ToolRegistry.createDefault(), "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken());
        List<AgentEvent> collected = drainUntilDone(events);

        assertTrue(collected.stream().noneMatch(event -> event instanceof AgentEvent.Approval));
        assertTrue(conversation.getMessages().stream()
                .flatMap(message -> message.toolResults().stream())
                .anyMatch(result -> result.error() && result.content().contains("Permission denied")));
    }

    @Test
    void loadSkillAutoExecutesInlineModeInMainConversation() throws Exception {
        writeSkill("demo", "inline", "none", "Inline Body $ARGUMENTS");
        Catalog catalog = Catalog.load(tempDir, Set.of());
        ActiveSkills active = new ActiveSkills();
        ToolRegistry registry = ToolRegistry.createDefault();
        registry.register(new LoadSkillTool(catalog, active, registry));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("use demo");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("load-1", "load_skill", "{\"name\":\"demo\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("inline done"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir),
                null, "", null, active, List.of()).run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events);

        assertEquals(2, client.calls);
        assertTrue(conversation.getMessages().stream()
                .anyMatch(message -> "user".equals(message.role()) && message.content().contains("Inline Body")));
        assertEquals("inline done", conversation.getMessages().getLast().content());
        assertTrue(active.names().isEmpty());
    }

    @Test
    void loadSkillAutoExecutesForkModeAndOnlyReturnsFinalResult() throws Exception {
        writeSkill("demo", "fork", "none", "Fork Body");
        Catalog catalog = Catalog.load(tempDir, Set.of());
        ActiveSkills active = new ActiveSkills();
        ToolRegistry registry = ToolRegistry.createDefault();
        registry.register(new LoadSkillTool(catalog, active, registry));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("use demo");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("load-1", "load_skill", "{\"name\":\"demo\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("fork result"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir),
                null, "", null, active, List.of()).run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events);

        assertEquals(2, client.calls);
        assertTrue(conversation.getMessages().stream()
                .noneMatch(message -> "user".equals(message.role()) && message.content().contains("Fork Body")));
        assertEquals("fork result", conversation.getMessages().getLast().content());
        assertTrue(active.names().isEmpty());
    }

    @Test
    void skillToolsAreVisibleOnlyAfterSkillLoadAndStayOutOfGlobalRegistry() throws Exception {
        writeSkill("tool-skill", "inline", "none", "Use the specialized tool.");
        Files.writeString(tempDir.resolve(".code-agent/skills/tool-skill/tool.json"), """
                {
                  "tools": [
                    {
                      "name": "skill-check",
                      "description": "Run the skill check",
                      "input_schema": {"type":"object","properties":{}},
                      "command": ["cmd", "/C", "echo skill-check"]
                    }
                  ]
                }
                """);
        Catalog catalog = Catalog.load(tempDir, Set.of());
        ActiveSkills active = new ActiveSkills();
        ToolRegistry registry = ToolRegistry.createDefault();
        registry.register(new LoadSkillTool(catalog, active, registry));
        ConversationManager conversation = new ConversationManager();
        conversation.addUserMessage("use tool skill");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("load-tool-skill", "load_skill", "{\"name\":\"tool-skill\"}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.ToolCallComplete("skill-check-1", "skill-check", "{}"),
                        new StreamEvent.StreamEnd("tool_calls", 0, 0)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 0, 0))
        ));

        BlockingQueue<AgentEvent> events = new Agent(client, registry, "dev", PermissionEngine.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken());
        drainUntilDone(events, Outcome.ALLOW_ONCE);

        assertFalse(toolNames(client.toolsByRequest.get(0)).contains("skill-check"));
        assertTrue(toolNames(client.toolsByRequest.get(1)).contains("skill-check"));
        assertTrue(registry.get("skill-check").isEmpty());
    }

    @Test
    void compactFailureBeforeToolRollsBackCurrentTurn() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addAssistantMessage("stable history");
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("u".repeat(4_000));
        CompactRuntime runtime = CompactRuntime.create(tempDir);
        runtime.setContextWindow(81_000);
        List<List<StreamEvent>> failures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            failures.add(List.of(new StreamEvent.Error("prompt_too_long")));
        }

        BlockingQueue<AgentEvent> queue = new Agent(new FakeClient(failures), new ToolRegistry(), "dev",
                PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint);
        List<AgentEvent> events = drainUntilDone(queue);

        assertEquals(checkpoint.messagesBeforeTurn(), conversation.getMessages());
        assertTrue(events.stream().anyMatch(AgentEvent.TurnRolledBack.class::isInstance));
        assertEquals(TurnStatus.FAILED, terminal(events).status());
    }

    @Test
    void ordinaryFailureRollsBackWithTruncationInsteadOfSnapshot() throws Exception {
        List<List<com.study.conversation.Message>> snapshots = new ArrayList<>();
        List<com.study.conversation.ConversationTruncation> truncations = new ArrayList<>();
        ConversationManager conversation = new ConversationManager(
                ignored -> { }, snapshots::add, truncations::add);
        conversation.copyFrom(List.of(com.study.conversation.Message.assistant("stable")));
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("current request");
        FakeClient client = new FakeClient(List.of(List.of(new StreamEvent.Error("request failed"))));

        List<AgentEvent> events = drainUntilDone(new Agent(client, new ToolRegistry(), "dev",
                PermissionEngine.create(tempDir), CompactRuntime.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint));

        assertEquals(checkpoint.messagesBeforeTurn(), conversation.getMessages());
        assertEquals(1, truncations.size());
        assertEquals(2, truncations.getFirst().fromSize());
        assertEquals(1, truncations.getFirst().toSize());
        assertTrue(snapshots.isEmpty());
        assertTrue(events.stream().anyMatch(AgentEvent.TurnRolledBack.class::isInstance));
    }

    @Test
    void emergencyCompactFailureRollsBackAndStopsLoop() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addAssistantMessage("stable history");
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("current request");
        CompactRuntime runtime = CompactRuntime.create(tempDir);
        runtime.setContextWindow(128_000);
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.Error("prompt_too_long")),
                List.of(new StreamEvent.Error("summary service unavailable"))));

        List<AgentEvent> events = drainUntilDone(new Agent(client, new ToolRegistry(), "dev",
                PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint));

        assertEquals(2, client.calls);
        assertEquals(checkpoint.messagesBeforeTurn(), conversation.getMessages());
        assertTrue(events.stream().anyMatch(AgentEvent.TurnRolledBack.class::isInstance));
        assertTrue(terminal(events).reason().contains("紧急压缩上下文失败"));
    }

    @Test
    void emergencyRetryFailureUsesSameReminderAndRollsBack() throws Exception {
        ConversationManager conversation = new ConversationManager();
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("plan current request");
        CompactRuntime runtime = CompactRuntime.create(tempDir);
        runtime.setContextWindow(128_000);
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.Error("prompt_too_long")),
                List.of(new StreamEvent.TextDelta("<summary>summary</summary>"),
                        new StreamEvent.StreamEnd("stop", 10, 5)),
                List.of(new StreamEvent.Error("prompt_too_long after compact"))));

        List<AgentEvent> events = drainUntilDone(new Agent(client, ToolRegistry.createDefault(), "dev",
                PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.PLAN, new CancelToken(), checkpoint));

        assertEquals(3, client.calls);
        assertEquals(client.requests.getFirst().reminder(), client.requests.getLast().reminder());
        assertTrue(client.requests.getLast().reminder().contains(Reminder.PLAN_REMINDER_FULL));
        assertEquals(checkpoint.messagesBeforeTurn(), conversation.getMessages());
        assertTrue(events.stream().anyMatch(AgentEvent.TurnRolledBack.class::isInstance));
        assertTrue(terminal(events).reason().contains("紧急压缩后重试失败"));
    }

    @Test
    void rollbackPersistenceFailureDoesNotEmitFalseRollbackEvent() throws Exception {
        ConversationManager conversation = new ConversationManager(null, ignored -> {
            throw new com.study.conversation.ConversationPersistenceException(
                    "snapshot failed", new java.io.IOException("disk full"));
        });
        conversation.addAssistantMessage("stable history");
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("u".repeat(4_000));
        List<com.study.conversation.Message> current = conversation.getMessages();
        CompactRuntime runtime = CompactRuntime.create(tempDir);
        runtime.setContextWindow(81_000);
        FakeClient client = new FakeClient(List.of(List.of(new StreamEvent.Error("summary unavailable"))));

        List<AgentEvent> events = drainUntilDone(new Agent(client, new ToolRegistry(), "dev",
                PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint));

        assertEquals(current, conversation.getMessages());
        assertTrue(events.stream().noneMatch(AgentEvent.TurnRolledBack.class::isInstance));
        assertTrue(terminal(events).reason().contains("会话回滚失败"));
    }

    @Test
    void newTurnRetriesCompactionAfterPreviousFailure() throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addAssistantMessage("stable history");
        CompactRuntime runtime = CompactRuntime.create(tempDir);
        runtime.setContextWindow(81_000);
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.Error("summary unavailable")),
                List.of(new StreamEvent.TextDelta("<summary>recovered summary</summary>"),
                        new StreamEvent.StreamEnd("stop", 10, 5)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 20, 5))));

        TurnCheckpoint first = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("a".repeat(4_000));
        drainUntilDone(new Agent(client, new ToolRegistry(), "dev", PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken(), first));

        TurnCheckpoint second = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("b".repeat(4_000));
        List<AgentEvent> secondEvents = drainUntilDone(new Agent(client, new ToolRegistry(), "dev",
                PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken(), second));

        assertEquals(3, client.calls);
        assertTrue(secondEvents.stream().anyMatch(AgentEvent.Compact.class::isInstance));
        assertEquals("done", conversation.getMessages().getLast().content());
    }

    @Test
    void unknownToolDoesNotPreventRollbackOnFollowingCompactFailure() throws Exception {
        String arguments = "{\"padding\":\"" + "x".repeat(30_000) + "\"}";
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("unknown", "MissingTool", arguments),
                        new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.Error("summary unavailable"))));

        assertNonExecutedToolStillRollsBack(client, new ToolRegistry(), HookEngine.empty(), Outcome.DENY_ONCE);
    }

    @Test
    void permissionDenialDoesNotPreventRollbackOnFollowingCompactFailure() throws Exception {
        String arguments = "{\"path\":\"" + jsonPath(tempDir.resolve("denied.txt"))
                + "\",\"content\":\"" + "x".repeat(30_000) + "\"}";
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("denied", "WriteFile", arguments),
                        new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.Error("summary unavailable"))));

        assertNonExecutedToolStillRollsBack(client, ToolRegistry.createDefault(), HookEngine.empty(), Outcome.DENY_ONCE);
    }

    @Test
    void compactFailureAfterToolKeepsTurnAndAddsAbortMarker() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new FixedResultTool("large-small", false,
                ToolExecutionResult.ok("r".repeat(30_000))));
        ConversationManager conversation = new ConversationManager();
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("run tool");
        CompactRuntime runtime = CompactRuntime.create(tempDir);
        runtime.setContextWindow(88_000);
        List<List<StreamEvent>> scripts = new ArrayList<>();
        scripts.add(List.of(new StreamEvent.ToolCallComplete("call-1", "large-small", "{}"),
                new StreamEvent.StreamEnd("tool_calls", 100, 10)));
        for (int i = 0; i < 8; i++) {
            scripts.add(List.of(new StreamEvent.Error("prompt_too_long")));
        }

        BlockingQueue<AgentEvent> queue = new Agent(new FakeClient(scripts), registry, "dev",
                PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint);
        List<AgentEvent> events = drainUntilDone(queue, Outcome.ALLOW_ONCE);

        assertTrue(conversation.getMessages().stream().anyMatch(message -> "tool".equals(message.role())));
        assertTrue(conversation.getMessages().getLast().content().contains("自动压缩上下文失败"));
        assertTrue(conversation.getMessages().getLast().content().contains("可重新发送消息重试"));
        assertTrue(events.stream().noneMatch(AgentEvent.TurnRolledBack.class::isInstance));
        assertEquals(TurnStatus.FAILED, terminal(events).status());
    }

    @Test
    void modelFailureAfterToolPersistsSpecificReasonInAssistantMarker() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new FixedResultTool("read-ok", true, ToolExecutionResult.ok("result")));
        ConversationManager conversation = new ConversationManager();
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("run tool");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("call-1", "read-ok", "{}"),
                        new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.Error("gateway timeout"))));

        List<AgentEvent> events = drainUntilDone(new Agent(client, registry, "dev",
                PermissionEngine.create(tempDir), CompactRuntime.create(tempDir))
                .run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint), Outcome.ALLOW_ONCE);

        assertTrue(conversation.getMessages().getLast().content().contains("gateway timeout"));
        assertEquals("gateway timeout", terminal(events).reason());
        assertEquals(TurnStatus.FAILED, terminal(events).status());
    }

    @Test
    void largeToolResultIsVisibleOnceThenOffloadedAfterFinalAssistant() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        String marker = "x".repeat(60_000) + "full-secret-marker";
        registry.register(new FixedResultTool("huge", false, ToolExecutionResult.ok(marker)));
        List<com.study.conversation.Message> appended = new ArrayList<>();
        List<List<com.study.conversation.Message>> replaced = new ArrayList<>();
        ConversationManager conversation = new ConversationManager(appended::add, replaced::add);
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("run huge");
        CompactRuntime runtime = CompactRuntime.create(tempDir);
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("call-1", "huge", "{}"),
                        new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 200, 5))));

        BlockingQueue<AgentEvent> queue = new Agent(client, registry, "dev", PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint);
        drainUntilDone(queue, Outcome.ALLOW_ONCE);

        assertTrue(client.requests.get(1).messages().stream().flatMap(message -> message.toolResults().stream())
                .anyMatch(result -> result.content().contains("full-secret-marker")));
        assertTrue(appended.stream().flatMap(message -> message.toolResults().stream())
                .anyMatch(result -> result.content().contains("[tool result compacted]")));
        assertTrue(appended.stream().flatMap(message -> message.toolResults().stream())
                .noneMatch(result -> result.content().contains("full-secret-marker")));
        assertTrue(conversation.getMessages().stream().flatMap(message -> message.toolResults().stream())
                .anyMatch(result -> result.content().contains("[tool result compacted]")));
        assertTrue(conversation.getMessages().stream().flatMap(message -> message.toolResults().stream())
                .noneMatch(result -> result.content().contains("full-secret-marker")));
        assertTrue(replaced.isEmpty());
        assertEquals("done", conversation.getMessages().getLast().content());
    }

    @Test
    void largeToolResultCleanupFailureDoesNotFailCompletedTurn() throws Exception {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new FixedResultTool("huge-failure", true,
                ToolExecutionResult.ok("secret-large-body-" + "x".repeat(60_000))));
        Path blocker = tempDir.resolve("spill-blocker");
        Files.writeString(blocker, "not a directory");
        CompactRuntime runtime = new CompactRuntime(
                new com.study.compact.SessionContext("test", tempDir, blocker));
        ConversationManager conversation = new ConversationManager();
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("run huge failure");
        FakeClient client = new FakeClient(List.of(
                List.of(new StreamEvent.ToolCallComplete("call-1", "huge-failure", "{}"),
                        new StreamEvent.StreamEnd("tool_calls", 100, 10)),
                List.of(new StreamEvent.TextDelta("done"), new StreamEvent.StreamEnd("stop", 200, 5))));

        List<AgentEvent> events = drainUntilDone(new Agent(client, registry, "dev",
                PermissionEngine.create(tempDir), runtime)
                .run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint), Outcome.ALLOW_ONCE);

        assertTrue(conversation.getMessages().stream().flatMap(message -> message.toolResults().stream())
                .anyMatch(result -> result.content().contains("secret-large-body")));
        assertEquals("done", conversation.getMessages().getLast().content());
        assertTrue(events.stream().noneMatch(AgentEvent.TurnRolledBack.class::isInstance));
        assertEquals(TurnStatus.SUCCEEDED, terminal(events).status());
    }

    private List<AgentEvent> drainUntilDone(BlockingQueue<AgentEvent> events) throws InterruptedException {
        return drainUntilDone(events, null);
    }

    private List<AgentEvent> drainUntilDone(BlockingQueue<AgentEvent> events, Outcome approval) throws InterruptedException {
        List<AgentEvent> collected = new ArrayList<>();
        while (true) {
            AgentEvent event = events.poll(5, TimeUnit.SECONDS);
            if (event == null) {
                throw new AssertionError("Timed out waiting for agent event");
            }
            collected.add(event);
            if (event instanceof AgentEvent.Approval request && approval != null) {
                request.request().respond().offer(approval);
            }
            if (event instanceof AgentEvent.Finished) {
                return collected;
            }
        }
    }

    private String jsonPath(Path path) {
        return path.toString().replace("\\", "\\\\");
    }

    private void assertNonExecutedToolStillRollsBack(FakeClient client, ToolRegistry registry,
                                                     HookEngine hooks, Outcome approval) throws Exception {
        ConversationManager conversation = new ConversationManager();
        conversation.addAssistantMessage("stable");
        TurnCheckpoint checkpoint = TurnCheckpoint.capture(conversation);
        conversation.addUserMessage("current request");
        CompactRuntime runtime = CompactRuntime.create(tempDir.resolve("non-executed-" + System.nanoTime()));
        runtime.setContextWindow(128_000);
        Agent agent = new Agent(client, registry, "dev", PermissionEngine.create(tempDir), runtime, "", null,
                null, List.of(), hooks, new HookRuntime());

        List<AgentEvent> events = drainUntilDone(
                agent.run(conversation, Mode.DEFAULT, new CancelToken(), checkpoint), approval);

        assertEquals(checkpoint.messagesBeforeTurn(), conversation.getMessages());
        assertTrue(events.stream().anyMatch(AgentEvent.TurnRolledBack.class::isInstance));
        assertEquals(TurnStatus.FAILED, terminal(events).status());
    }

    private AgentEvent.Finished terminal(List<AgentEvent> events) {
        List<AgentEvent.Finished> terminals = events.stream()
                .filter(AgentEvent.Finished.class::isInstance)
                .map(AgentEvent.Finished.class::cast)
                .toList();
        assertEquals(1, terminals.size());
        return terminals.getFirst();
    }

    private static List<String> toolNames(List<Map<String, Object>> tools) {
        return tools.stream().map(tool -> String.valueOf(tool.get("name"))).toList();
    }

    private void writeSkill(String name, String mode, String forkContext, String body) throws Exception {
        Path dir = tempDir.resolve(".code-agent/skills").resolve(name);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), """
                ---
                name: %s
                description: Demo skill
                mode: %s
                fork_context: %s
                ---

                %s
                """.formatted(name, mode, forkContext, body));
    }

    private static final class FakeClient implements LlmClient {
        private final List<List<StreamEvent>> scripts;
        private final boolean endlessUnknown;
        private int index;
        private int calls;
        private List<Map<String, Object>> lastTools = List.of();
        private final List<List<Map<String, Object>>> toolsByRequest = new ArrayList<>();
        private final List<Request> requests = new ArrayList<>();
        private Request lastRequest;

        private FakeClient(List<List<StreamEvent>> scripts) {
            this(scripts, false);
        }

        private FakeClient(List<List<StreamEvent>> scripts, boolean endlessUnknown) {
            this.scripts = scripts;
            this.endlessUnknown = endlessUnknown;
        }

        @Override
        public com.study.llm.LlmStream stream(Request request) {
            BlockingQueue<StreamEvent> queue = new LinkedBlockingQueue<>();
            calls++;
            lastRequest = request;
            requests.add(request);
            lastTools = List.copyOf(request.tools());
            toolsByRequest.add(lastTools);
            if (endlessUnknown) {
                queue.add(new StreamEvent.ToolCallComplete("unknown-" + calls, "MissingTool", "{}"));
                queue.add(new StreamEvent.StreamEnd("tool_calls", 0, 0));
            } else {
                scripts.get(index++).forEach(queue::add);
            }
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

    private record TestTool(String name, boolean readOnly, ThrowingRunnable runnable) implements Tool {
        @Override
        public String description() {
            return name;
        }

        @Override
        public Map<String, Object> schema() {
            return Map.of("type", "object", "properties", Map.of());
        }

        @Override
        public ToolExecutionResult execute(Map<String, Object> args) {
            try {
                runnable.run();
                return ToolExecutionResult.ok(name + " done");
            } catch (Exception e) {
                return ToolExecutionResult.error(e.getMessage());
            }
        }
    }

    private record DeferredTestTool(String name, boolean readOnly) implements Tool {
        @Override
        public String description() {
            return name;
        }

        @Override
        public Map<String, Object> schema() {
            return Map.of("type", "object", "properties", Map.of());
        }

        @Override
        public boolean shouldDefer() {
            return true;
        }

        @Override
        public ToolExecutionResult execute(Map<String, Object> args) {
            return ToolExecutionResult.ok(name + " done");
        }
    }

    private record FixedResultTool(String name, boolean readOnly, ToolExecutionResult result) implements Tool {
        @Override
        public String description() {
            return name;
        }

        @Override
        public Map<String, Object> schema() {
            return Map.of("type", "object", "properties", Map.of());
        }

        @Override
        public ToolExecutionResult execute(Map<String, Object> args) {
            return result;
        }
    }

    private record RegisteringResultTool(String name, boolean readOnly, ToolRegistry registry, Tool toolToRegister,
                                         ToolExecutionResult result) implements Tool {
        @Override
        public String description() {
            return name;
        }

        @Override
        public Map<String, Object> schema() {
            return Map.of("type", "object", "properties", Map.of());
        }

        @Override
        public ToolExecutionResult execute(Map<String, Object> args) {
            registry.register(toolToRegister);
            return result;
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
