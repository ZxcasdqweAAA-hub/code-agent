package com.study.task;

import com.study.agent.Agent;
import com.study.agent.CancelToken;
import com.study.conversation.ConversationManager;

import java.time.Instant;
import com.study.permission.Outcome;

public final class BackgroundTask {
    private final String id;
    private final String name;
    private final Agent agent;
    private final ConversationManager conversation;
    private final String task;
    private final Instant startTime;
    private final CancelToken cancelToken;
    private volatile Status status;
    private volatile String result = "";
    private volatile String error = "";
    private volatile Instant endTime;
    private volatile PendingApproval pendingApproval;
    private final Runnable cleanup;
    private BackgroundAgentStore.StoredBackgroundAgent stored;
    private volatile boolean finished;
    private volatile boolean delivered;
    private String teamAgentId;
    void controlled(String agentId) { teamAgentId = agentId; }
    public boolean controlled() { return teamAgentId != null; }
    public String teamAgentId() { return teamAgentId; }
    void waitingForMessage() { status = Status.WAITING_MESSAGE; pendingApproval = null; endTime = Instant.now(); }
    private final java.util.concurrent.CountDownLatch completion = new java.util.concurrent.CountDownLatch(1);
    public boolean delivered() { return delivered; }
    void markDelivered() { delivered = true; }

    void attach(BackgroundAgentStore.StoredBackgroundAgent stored) { this.stored = stored; }
    public BackgroundAgentStore.StoredBackgroundAgent stored() { return stored; }
    public boolean persistent() { return stored != null; }
    public boolean finished() { return finished; }
    void markFinished() { finished = true; completion.countDown(); }
    void awaitFinished(long nanos) throws InterruptedException {
        completion.await(Math.max(0, nanos), java.util.concurrent.TimeUnit.NANOSECONDS);
    }

    void restoreTerminal(BackgroundAgentState state) {
        status = Status.valueOf(state.status());
        result = state.result() == null ? "" : state.result();
        error = state.error() == null ? "" : state.error();
        endTime = Instant.ofEpochMilli(state.ts());
        markFinished();
    }

    BackgroundTask(String id, String name, Agent agent, ConversationManager conversation, String task, CancelToken cancelToken) {
        this(id, name, agent, conversation, task, cancelToken, null);
    }

    BackgroundTask(String id, String name, Agent agent, ConversationManager conversation, String task,
                   CancelToken cancelToken, Runnable cleanup) {
        this.id = id;
        this.name = name == null ? "" : name;
        this.agent = agent;
        this.conversation = conversation;
        this.task = task == null ? "" : task;
        this.cancelToken = cancelToken;
        this.cleanup = cleanup;
        this.startTime = Instant.now();
        this.status = Status.RUNNING;
    }

    Runnable cleanup() {
        return cleanup;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public Agent agent() {
        return agent;
    }

    public ConversationManager conversation() {
        return conversation;
    }

    public String task() {
        return task;
    }

    public Instant startTime() {
        return startTime;
    }

    public Instant endTime() {
        return endTime;
    }

    public Status status() {
        return status;
    }

    public String result() {
        return result;
    }

    public String error() {
        return error;
    }

    public PendingApproval pendingApproval() {
        return pendingApproval;
    }

    public void cancel() {
        cancelToken.cancel();
        PendingApproval pending = pendingApproval;
        if (pending != null) {
            pending.request().respond().offer(Outcome.DENY_ONCE);
        }
    }

    synchronized void waitForApproval(PendingApproval pending) {
        if (status == Status.RUNNING) {
            pendingApproval = pending;
            status = Status.WAITING_APPROVAL;
        }
    }

    synchronized boolean respondApproval(String approvalId, Outcome outcome) {
        PendingApproval pending = pendingApproval;
        if (pending == null || !pending.id().equals(approvalId)) {
            return false;
        }
        boolean offered = pending.request().respond().offer(outcome);
        if (offered) {
            pendingApproval = null;
            status = Status.RUNNING;
        }
        return offered;
    }

    synchronized void clearApproval(String approvalId) {
        if (pendingApproval != null && pendingApproval.id().equals(approvalId)) {
            pendingApproval = null;
            if (status == Status.WAITING_APPROVAL) {
                status = Status.RUNNING;
            }
        }
    }

    void complete(String result) {
        this.pendingApproval = null;
        this.result = result == null ? "" : result;
        this.status = Status.COMPLETED;
        this.endTime = Instant.now();
    }

    void fail(Throwable throwable) {
        this.pendingApproval = null;
        this.error = failureMessage(throwable);
        this.status = Status.FAILED;
        this.endTime = Instant.now();
    }

    private static String failureMessage(Throwable throwable) {
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        for (Throwable cause = throwable; cause != null && seen.add(cause); cause = cause.getCause()) {
            if (cause.getMessage() != null && !cause.getMessage().isBlank()) return cause.getMessage();
        }
        return throwable == null ? "后台任务执行失败" : throwable.getClass().getName();
    }

    void cancelled() {
        this.pendingApproval = null;
        this.status = Status.CANCELLED;
        this.endTime = Instant.now();
    }
}
