package com.study.team.runtime;
import com.study.agent.RunOutcome;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
class AgentMailboxRunnerTest {
    @Test void newArrivalDuringExitWaitsForOldThreadAndNeverOverlaps() throws Exception {
        var firstEntered = new CountDownLatch(1); var finishFirst = new CountDownLatch(1);
        var secondDone = new CountDownLatch(1); var runs = new AtomicInteger(); var concurrent = new AtomicInteger();
        var maxConcurrent = new AtomicInteger(); var reports = new CopyOnWriteArrayList<RunPurpose>();
        try (var runner = new AgentMailboxRunner("agent_a", false, (ticket, control, cancel) -> {
            int active = concurrent.incrementAndGet(); maxConcurrent.accumulateAndGet(active, Math::max);
            try {
                control.consumed(ticket.pendingSequence());
                if (runs.incrementAndGet() == 1) { firstEntered.countDown(); assertTrue(finishFirst.await(5, TimeUnit.SECONDS)); }
                return new RunOutcome(RunEnd.SUCCEEDED, "done", "");
            } finally { concurrent.decrementAndGet(); }
        }, (key, outcome) -> { reports.add(key.purpose()); if (reports.size() == 2) secondDone.countDown(); })) {
            runner.assign(new TaskKey("task_a", 1));
            assertTrue(firstEntered.await(5, TimeUnit.SECONDS));
            runner.signal(1); runner.signal(2);
            assertEquals(1, runs.get());
            finishFirst.countDown(); assertTrue(secondDone.await(5, TimeUnit.SECONDS));
            assertTrue(runner.awaitStopped(5000));
            assertEquals(1, maxConcurrent.get());
            assertEquals(List.of(RunPurpose.TASK, RunPurpose.MESSAGE), reports);
            assertEquals(2, runner.state().consumedSequence());
        } finally { finishFirst.countDown(); }
    }
    @Test void waitingTaskResumesAndStoppedMemberDoesNotWake() throws Exception {
        var firstDone = new CountDownLatch(1); var resumed = new CountDownLatch(1); var runs = new AtomicInteger();
        try (var runner = new AgentMailboxRunner("agent_a", false, (ticket, control, cancel) -> {
            assertEquals(RunPurpose.TASK, ticket.key().purpose());
            control.consumed(ticket.pendingSequence());
            return new RunOutcome(runs.incrementAndGet() == 1 ? RunEnd.WAITING_MESSAGE : RunEnd.SUCCEEDED, "", "");
        }, (key, outcome) -> { if (outcome.end() == RunEnd.WAITING_MESSAGE) firstDone.countDown(); else resumed.countDown(); })) {
            runner.assign(new TaskKey("task_a", 1)); assertTrue(firstDone.await(5, TimeUnit.SECONDS));
            runner.signal(1); assertTrue(resumed.await(5, TimeUnit.SECONDS)); assertTrue(runner.awaitStopped(5000));
            runner.stop(); runner.signal(2);
            assertEquals(2, runs.get()); assertNull(runner.state().activeRunId());
        }
    }
    @Test void failedFormalTaskNeedsExplicitReassignmentBeforeAnotherTaskRun() throws Exception {
        var purposes = new CopyOnWriteArrayList<RunPurpose>();
        var done = new CountDownLatch(2);
        try (var runner = new AgentMailboxRunner("agent_a", false, (ticket, control, cancel) -> {
            control.consumed(ticket.pendingSequence());
            return new RunOutcome(ticket.key().purpose() == RunPurpose.TASK ? RunEnd.FAILED : RunEnd.SUCCEEDED, "", "fixture");
        }, (key, result) -> { purposes.add(key.purpose()); done.countDown(); })) {
            runner.assign(new TaskKey("task_a", 1)); assertTrue(runner.awaitStopped(5000));
            runner.signal(1); assertTrue(done.await(5, TimeUnit.SECONDS)); assertTrue(runner.awaitStopped(5000));
            assertEquals(List.of(RunPurpose.TASK, RunPurpose.MESSAGE), purposes);
        }
    }

}
