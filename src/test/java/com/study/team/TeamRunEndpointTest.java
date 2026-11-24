package com.study.team;
import com.study.agent.*;
import com.study.permission.Mode;
import com.study.task.Manager;
import com.study.team.runtime.*;
import com.study.team.session.TeamSessionStore;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;
class TeamRunEndpointTest {
    @TempDir Path session;
    @Test void distinctRunsShareSessionButCannotBeReopenedThroughOrdinaryResume() throws Exception {
        var client = new ScriptedClient(ScriptedClient.done("first"), ScriptedClient.done("second"));
        var agent = new Agent(client, new ToolRegistry());
        try (var manager = new Manager(); var store = TeamSessionStore.create(session, "fake")) {
            var control = new TeamRunControl(() -> 0, () -> 0, ignored -> {});
            for (int number = 1; number <= 2; number++) {
                var key = new RunKey("run_" + number, "agent_a", new TaskKey("task_a", 1), RunPurpose.TASK);
                var result = manager.runControlled(new RunTicket(key, 0, 0), agent, store.conversation(),
                        "step " + number, Mode.DEFAULT, control, new CancelToken());
                assertEquals(RunEnd.SUCCEEDED, result.end());
                assertTrue(manager.get(key.runId()).orElseThrow().finished());
                assertTrue(manager.get(key.runId()).orElseThrow().controlled());
                assertFalse(manager.resume(key.runId(), "not allowed"));
            }
            assertEquals(4, store.conversation().size());
            assertEquals(2, client.requests.size());
        }
    }
}
