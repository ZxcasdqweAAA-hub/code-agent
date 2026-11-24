package com.study.agent;
import com.study.conversation.ConversationManager;
import com.study.llm.*;
import com.study.permission.Mode;
import com.study.session.SessionLoader;
import com.study.team.runtime.*;
import com.study.team.session.TeamSessionStore;
import com.study.tool.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
class TeamWaitTest {
    @TempDir Path session;
    @Test void persistsWholeMixedToolBatchBeforeWaitingAndResumesSameHistory() throws Exception {
        var control = new TeamRunControl(() -> 0, () -> 0, ignored -> {});
        var registry = new ToolRegistry();
        registry.register(new Stub("SendMessage", () -> control.requestWait("send_a")));
        registry.register(new Stub("OtherTool", () -> {}));
        var requests = new AtomicInteger();
        LlmClient client = new LlmClient() {
            public String name() { return "fake"; } public String model() { return "fake"; }
            public LlmStream stream(Request request) {
                int iteration = requests.incrementAndGet();
                var events = new LinkedBlockingQueue<StreamEvent>();
                if (iteration == 1) {
                    events.add(new StreamEvent.ToolCallComplete("send_a", "SendMessage", "{}"));
                    events.add(new StreamEvent.ToolCallComplete("other_a", "OtherTool", "{}"));
                } else events.add(new StreamEvent.TextDelta("complete report"));
                events.add(new StreamEvent.StreamEnd("stop", 0, 0));
                return new LlmStream() {
                    public BlockingQueue<StreamEvent> events() { return events; }
                    public void cancel() {} public boolean isCancelled() { return false; } public void close() {}
                };
            }
        };
        var agent = new Agent(client, registry);
        try (var store = TeamSessionStore.create(session, "fake")) {
            var first = agent.runUntilBoundary(store.conversation(), "task", new CancelToken(), Mode.DEFAULT, control);
            assertEquals(RunEnd.WAITING_MESSAGE, first.end()); assertEquals(1, requests.get());
            assertTrue(store.conversation().isToolBatchClosed());
            var persisted = SessionLoader.inspectForResume(session);
            assertEquals(2, persisted.messages().stream().flatMap(m -> m.toolResults().stream()).count());
            assertTrue(persisted.repairs().isEmpty());
            var resumed = agent.runUntilBoundary(store.conversation(), "", new CancelToken(), Mode.DEFAULT,
                    new TeamRunControl(() -> 1, () -> 1, ignored -> {}));
            assertEquals(RunEnd.SUCCEEDED, resumed.end()); assertEquals("complete report", resumed.report());
            assertEquals(2, requests.get());
        }
    }
    private record Stub(String name, Runnable action) implements Tool {
        public String description() { return name; }
        public Map<String, Object> schema() { return ToolSupport.objectSchema(Map.of()); }
        public boolean readOnly() { return true; }
        public ToolExecutionResult execute(Map<String, Object> args) { action.run(); return ToolExecutionResult.ok("queued"); }
    }
}
