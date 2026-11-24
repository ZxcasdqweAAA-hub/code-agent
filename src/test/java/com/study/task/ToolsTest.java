package com.study.task;

import com.study.agent.Agent;
import com.study.agent.CancelToken;
import com.study.agent.ApprovalRequest;
import com.study.permission.Outcome;
import com.study.conversation.ConversationManager;
import com.study.llm.LlmClient;
import com.study.llm.Request;
import com.study.llm.StreamEvent;
import com.study.tool.ToolExecutionResult;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolsTest {
    @Test
    void taskListAndGetReturnTaskJson() throws Exception {
        try (Manager manager = new Manager()) {
        String id = manager.launch(new Agent(new FakeClient("done"), ToolRegistry.createDefault()),
                new ConversationManager(), "demo", "task");
        waitDone(manager);

        ToolExecutionResult list = new TaskListTool(manager).execute(Map.of());
        ToolExecutionResult get = new TaskGetTool(manager).execute(Map.of("task_id", id));

        assertEquals(false, list.error());
        assertTrue(list.content().contains(id));
        assertEquals(false, get.error());
        assertTrue(get.content().contains("done"));
        }
    }

    @Test
    void taskStopUnknownReturnsError() {
        try (Manager manager = new Manager()) {
        ToolExecutionResult result = new TaskStopTool(manager).execute(Map.of("task_id", "missing"));

        assertEquals(true, result.error());
        }
    }

    @Test
    void backgroundApprovalIsAddressedByTaskAndApprovalId() throws Exception {
        try (Manager manager = new Manager()) {
            String id = manager.launch(new Agent(new FakeClient("done", 500), ToolRegistry.createDefault()),
                    new ConversationManager(), "approval-demo", "task");
            BackgroundTask task = manager.get(id).orElseThrow();
            ApprovalRequest request = new ApprovalRequest("Bash", "echo test", "approval required");
            AtomicReference<Outcome> received = new AtomicReference<>();
            Thread waiter = Thread.ofVirtual().start(() ->
                    received.set(manager.awaitApproval(id, request, new CancelToken())));

            for (int i = 0; i < 20 && task.pendingApproval() == null; i++) {
                Thread.sleep(20);
            }
            PendingApproval pending = task.pendingApproval();
            assertTrue(pending != null);
            assertEquals(Status.WAITING_APPROVAL, task.status());

            ToolExecutionResult response = new TaskRespondTool(manager).execute(Map.of(
                    "task_id", id,
                    "approval_id", pending.id(),
                    "decision", "approve"));
            waiter.join();

            assertEquals(false, response.error());
            assertEquals(Outcome.ALLOW_ONCE, received.get());
            assertEquals(null, task.pendingApproval());
        }
    }

    private void waitDone(Manager manager) throws InterruptedException {
        var task = manager.list().getFirst();
        task.awaitFinished(java.util.concurrent.TimeUnit.SECONDS.toNanos(5));
        assertTrue(task.finished(), "Background task must actually exit before querying its final result");
    }

    private static final class FakeClient implements LlmClient {
        private final String text;
        private final long delayMillis;

        private FakeClient(String text) {
            this(text, 0);
        }

        private FakeClient(String text, long delayMillis) {
            this.text = text;
            this.delayMillis = delayMillis;
        }

        @Override
        public com.study.llm.LlmStream stream(Request request) {
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            BlockingQueue<StreamEvent> queue = new LinkedBlockingQueue<>();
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
