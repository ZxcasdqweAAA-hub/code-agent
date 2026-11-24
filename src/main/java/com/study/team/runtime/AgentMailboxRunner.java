package com.study.team.runtime;

import com.study.agent.*;
import java.util.UUID;
import java.util.function.BiConsumer;

/** One slot serializes starts, message arrival and genuine thread exit. */
public final class AgentMailboxRunner implements AutoCloseable {
    private final Object lock = new Object();
    private final String agentId;
    private final boolean lead;
    private final AgentRunEndpoint endpoint;
    private final BiConsumer<RunKey, RunOutcome> onOutcome;
    private boolean enabled = true;
    private boolean scheduled;
    private boolean formalOutstanding;
    private TaskKey task;
    private RunKey active;
    private CancelToken cancel;
    private Thread runningThread;
    private long pendingSequence;
    private long consumedSequence;
    private long failedSequence;
    private RunOutcome lastOutcome;
    private String lastError = "";
    private boolean closed;

    public AgentMailboxRunner(String agentId, boolean lead, AgentRunEndpoint endpoint,
                              BiConsumer<RunKey, RunOutcome> onOutcome) {
        this.agentId = agentId; this.lead = lead; this.endpoint = endpoint; this.onOutcome = onOutcome;
    }
    public record State(String activeRunId, long pendingSequence, long consumedSequence,
                        boolean enabled, RunOutcome lastOutcome, String error) {}
    public String agentId() { return agentId; }
    public State state() {
        synchronized (lock) { return new State(active == null ? null : active.runId(), pendingSequence,
                consumedSequence, enabled, lastOutcome, lastError); }
    }
    public void signal(long sequence) {
        synchronized (lock) { pendingSequence = Math.max(pendingSequence, sequence); }
        kick();
    }
    public void assign(TaskKey key) {
        synchronized (lock) {
            if (!enabled || closed) throw new IllegalStateException("Agent stopped");
            if (active != null || scheduled) throw new IllegalStateException("Agent already running or scheduled");
            if (task != null && !task.taskId().equals(key.taskId())) throw new IllegalStateException("Member already owns another task");
            task = key; formalOutstanding = true; scheduled = true;
        }
        kick();
    }
    public boolean isBusy() { synchronized (lock) { return active != null || scheduled; } }
    public void prepare(TaskKey key) {
        synchronized (lock) {
            if (active != null || task != null) throw new IllegalStateException("Slot already initialized");
            task = key; formalOutstanding = true;
        }
    }
    public void startPreparedTask() {
        synchronized (lock) {
            if (!enabled || closed || task == null) throw new IllegalStateException("Task cannot start");
            if (active != null || !formalOutstanding) return;
            scheduled = true;
        }
        kick();
    }
    private void consumed(long sequence) {
        synchronized (lock) {
            consumedSequence = Math.max(consumedSequence, sequence);
            pendingSequence = Math.max(pendingSequence, consumedSequence);
        }
    }
    private void kick() {
        Thread thread;
        synchronized (lock) {
            if (!enabled || closed || active != null || !scheduled && pendingSequence <= Math.max(consumedSequence, failedSequence)) return;
            var purpose = lead ? RunPurpose.LEAD : formalOutstanding ? RunPurpose.TASK : RunPurpose.MESSAGE;
            var key = new RunKey("run_" + UUID.randomUUID().toString().replace("-", ""), agentId, task, purpose);
            active = key;
            scheduled = false;
            cancel = new CancelToken();
            var ticket = new RunTicket(key, pendingSequence, consumedSequence);
            var token = cancel;
            var control = new TeamRunControl(() -> state().pendingSequence(), () -> state().consumedSequence(), this::consumed);
            thread = Thread.ofVirtual().name("team-" + agentId).unstarted(() -> execute(ticket, control, token));
            runningThread = thread;
        }
        try {
            thread.start();
            Thread.ofVirtual().name("team-exit-" + agentId).start(() -> {
                try { thread.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                exited(thread);
            });
        } catch (RuntimeException e) {
            synchronized (lock) {
                if (runningThread == thread && thread.getState() == Thread.State.NEW) {
                    active = null; runningThread = null; scheduled = true; lastError = e.toString();
                }
            }
            throw e;
        }
    }
    private void execute(RunTicket ticket, TeamRunControl control, CancelToken token) {
        RunOutcome outcome;
        try { outcome = endpoint.run(ticket, control, token); }
        catch (Throwable e) { outcome = new RunOutcome(token.isCancelled() ? RunEnd.CANCELLED : RunEnd.FAILED, "", e.toString()); }
        if (token.isCancelled()) outcome = new RunOutcome(RunEnd.CANCELLED, outcome.report(), outcome.error());
        synchronized (lock) {
            if (!ticket.key().equals(active)) return;
            lastOutcome = outcome;
            if (outcome.end() == RunEnd.FAILED) failedSequence = pendingSequence;
            if (ticket.key().purpose() == RunPurpose.TASK && outcome.end() != RunEnd.WAITING_MESSAGE) formalOutstanding = false;
            if (outcome.end() == RunEnd.CANCELLED) enabled = false;
        }
        try { onOutcome.accept(ticket.key(), outcome); }
        catch (RuntimeException e) { synchronized (lock) { lastError = "Result commit failed: " + e; enabled = false; } }
    }
    private void exited(Thread thread) {
        synchronized (lock) {
            if (runningThread != thread) return;
            active = null; runningThread = null; cancel = null; lock.notifyAll();
        }
        kick();
    }
    public void stop() {
        synchronized (lock) { enabled = false; if (cancel != null) cancel.cancel(); }
    }
    public boolean awaitStopped(long timeoutMillis) throws InterruptedException {
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        synchronized (lock) {
            while (active != null) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) return false;
                java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(lock, remaining);
            }
            return true;
        }
    }
    @Override public void close() { synchronized (lock) { closed = true; } stop(); }
}
