package com.study.team;

import com.study.agent.Agent;
import com.study.permission.Mode;
import com.study.task.Manager;
import com.study.team.mailbox.Mailbox;
import com.study.team.runtime.*;
import com.study.team.session.TeamSessionStore;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Coordinates team-only multi-run sessions; never reopens an ordinary background terminal state. */
public final class TeamCoordinator implements AutoCloseable {
    private record Endpoint(String teamId, Agent agent, TeamSessionStore store, AgentMailboxRunner runner) {}
    private final TeamManager manager;
    private final Manager tasks;
    private final Map<String, Endpoint> endpoints = new ConcurrentHashMap<>();
    private final java.util.concurrent.ScheduledExecutorService compensation = java.util.concurrent.Executors
            .newSingleThreadScheduledExecutor(r -> { var t = new Thread(r, "team-compensation"); t.setDaemon(true); return t; });
    private volatile String lastError = "";
    private volatile boolean closed;
    public record LeadWake(String sessionId,String teamId,String agentId) {}
    private record LeadTarget(String sessionId,java.util.function.Consumer<LeadWake> wake) {}
    private volatile LeadTarget leadTarget;
    public void attachLead(String sessionId,java.util.function.Consumer<LeadWake> wake) {
        leadTarget = sessionId == null || wake == null ? null : new LeadTarget(sessionId,wake);
    }
    public TeamCoordinator(TeamManager manager, Manager tasks) { this.manager = manager; this.tasks = tasks; }

    public void startCompensation() {
        compensation.scheduleWithFixedDelay(() -> {
            try { scan(); } catch (IOException | RuntimeException e) { lastError = e.toString(); }
        }, 250, 250, java.util.concurrent.TimeUnit.MILLISECONDS);
    }
    public String lastError() { return lastError; }
    /** Scans durable pending work only; an empty scan makes no model request. */
    public void scan() throws IOException {
        if (closed) return;
        for (var snapshot : manager.repository().list()) {
            manager.dispatchPending(snapshot.team().teamId());
            manager.repository().inspect(snapshot.team().teamId(), current -> {
                if (current.team().status() != TeamStatus.OPEN) return null;
                var target=leadTarget;
                var lead=current.members().get(current.team().leadId());
                if(target!=null && target.sessionId().equals(current.team().leadSessionId()) && lead!=null && lead.enabled()
                        && !new Mailbox(manager.repository(),current.team().teamId()).readUnread(lead.agentId()).messages().isEmpty())
                    target.wake().accept(new LeadWake(target.sessionId(),current.team().teamId(),lead.agentId()));
                for (var endpoint : endpoints.values()) {
                    if (!endpoint.teamId().equals(current.team().teamId())) continue;
                    var member = current.members().get(endpoint.runner().agentId());
                    if (member == null || !member.enabled() || !member.creationState().equals("READY")) continue;
                    var task = current.tasks().get(member.taskId());
                    if (task != null && task.status() == com.study.team.tasks.Status.PENDING
                            && member.agentId().equals(task.assignment().agentId()) && !endpoint.runner().isBusy()) {
                        endpoint.runner().assign(new TaskKey(task.id(), task.attempt()));
                    }
                    var messages = new Mailbox(manager.repository(), endpoint.teamId()).readUnread(member.agentId()).messages();
                    if (!messages.isEmpty()) endpoint.runner().signal(messages.getLast().sequence());
                }
                return null;
            });
        }
    }

    public AgentMailboxRunner register(String teamId, MemberState member, Agent agent, TeamSessionStore store, Mode mode) {
        var runner = new AgentMailboxRunner(member.agentId(), member.role() == TeamRole.LEAD,
                (ticket, control, cancel) -> {
                    manager.recordStarted(teamId, ticket.key());
                    agent.setSafeBoundary(() -> {
                        try {
                            var consumed = TeamSessionStore.consume(store.conversation(), new Mailbox(manager.repository(), teamId), member.agentId());
                            if (consumed.count() > 0) control.consumed(consumed.sequence());
                        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
                    });
                    return tasks.runControlled(ticket, agent, store.conversation(), "",
                            TeamAgentFactory.stricter(mode, manager.effectiveMode(member.permissionMode())), control, cancel);
                }, (key, result) -> {
                    try {
                        if (result.end() == RunEnd.CANCELLED) manager.stopMember(teamId, key.agentId());
                        manager.recordResult(teamId, key, result.end(), result.report(), result.error());
                        manager.dispatchPending(teamId);
                    }
                    catch (IOException e) { throw new java.io.UncheckedIOException(e); }
                });
        if (!member.enabled()) runner.stop();
        try {
            var task = manager.repository().read(teamId).tasks().get(member.taskId());
            if (task != null && member.agentId().equals(task.assignment().agentId())
                    && (task.status() == com.study.team.tasks.Status.PENDING || task.status() == com.study.team.tasks.Status.RUNNING))
                runner.prepare(new TaskKey(task.id(), task.attempt()));
        } catch (IOException e) { runner.close(); throw new java.io.UncheckedIOException(e); }
        var endpoint = new Endpoint(teamId, agent, store, runner);
        if (endpoints.putIfAbsent(member.agentId(), endpoint) != null) {
            runner.close(); throw new IllegalStateException("Agent endpoint already registered");
        }
        return runner;
    }
    public Optional<AgentMailboxRunner> runner(String agentId) {
        return Optional.ofNullable(endpoints.get(agentId)).map(Endpoint::runner);
    }
    public void start(String agentId, TaskKey task) {
        runner(agentId).orElseThrow(() -> new IllegalStateException("Member endpoint unavailable")).assign(task);
    }
    public boolean busy(String agentId) { return runner(agentId).map(AgentMailboxRunner::isBusy).orElse(false); }
    public void startPrepared(String agentId) {
        runner(agentId).orElseThrow(() -> new IllegalStateException("Member endpoint unavailable")).startPreparedTask();
    }
    public void stopAndRelease(String agentId) throws IOException {
        var endpoint = endpoints.get(agentId);
        if (endpoint == null) return;
        endpoint.runner().stop();
        try {
            if (!endpoint.runner().awaitStopped(5000)) throw new IOException("Member is still stopping");
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IOException(e); }
        endpoint.store().close(); endpoints.remove(agentId, endpoint);
    }
    /** Restore only the explicitly selected primary session, without replaying tool calls. */
    public synchronized List<String> restore(Agent parent) throws IOException {
        var binding = manager.repository().bindingForSession(parent.invocation().sessionId());
        if (binding.isEmpty()) return List.of();
        String teamId = binding.get().teamId();
        manager.dispatchPending(teamId);
        var warnings = new ArrayList<String>();
        for (var member : manager.repository().read(teamId).members().values()) {
            if (member.role() != TeamRole.MEMBER || !member.enabled() || endpoints.containsKey(member.agentId())) continue;
            TeamSessionStore store = null;
            try {
                if (!member.creationState().equals("READY")) throw new IOException("Member setup was interrupted: " + member.creationState());
                if (!member.model().equals(parent.client().model())) throw new IOException("Saved model is unavailable in current configuration: " + member.model());
                PathCheck.session(manager.repositoryProjectRoot(), member.sessionDir());
                PathCheck.worktree(manager.repositoryProjectRoot(), member.worktreePath(), member.branch());
                var launch = TeamLaunch.read(manager.repository().memberDir(teamId, member.agentId()).resolve("launch.json"));
                if (launch.schemaVersion() != 1 || launch.definition() == null || launch.systemPrompt() == null)
                    throw new IOException("Unsupported saved role snapshot");
                store = TeamSessionStore.open(java.nio.file.Path.of(member.sessionDir()), member.model());
                var agent = new TeamAgentFactory(manager).build(parent, launch.definition(), member, store, launch.systemPrompt());
                var runner = register(teamId, member, agent, store, manager.effectiveMode(member.permissionMode()));
                store = null; // Endpoint now owns the writer.
                var task = manager.repository().read(teamId).tasks().get(member.taskId());
                boolean waiting = member.lastRun() != null && member.lastRun().reason().equals("WAITING_MESSAGE");
                if (task != null && member.agentId().equals(task.assignment().agentId())
                        && (task.status() == com.study.team.tasks.Status.PENDING || task.status() == com.study.team.tasks.Status.RUNNING && !waiting))
                    runner.startPreparedTask();
            } catch (IOException | RuntimeException e) {
                if (store != null) store.close();
                String warning = member.name() + ": recovery stopped; " + e.getMessage();
                warnings.add(warning);
                manager.stopMember(teamId, member.agentId());
                Persistence.writeJson(manager.repository().memberDir(teamId, member.agentId()).resolve("recovery-error.json"),
                        Map.of("error", warning, "at", System.currentTimeMillis()));
            }
        }
        scan();
        return List.copyOf(warnings);
    }
    private static final class PathCheck {
        static java.nio.file.Path owned(java.nio.file.Path root, String directory, String kind) throws IOException {
            if (directory == null || directory.isBlank()) throw new IOException("Missing " + kind + " path");
            var path = java.nio.file.Path.of(directory).toAbsolutePath().normalize();
            var expected = root.resolve(".code-agent").resolve(kind).toAbsolutePath().normalize();
            if (!expected.equals(path.getParent()) || !java.nio.file.Files.isDirectory(path)
                    || !path.toRealPath().getParent().equals(expected.toRealPath())) throw new IOException("Unavailable project " + kind + " directory");
            return path;
        }
        static void session(java.nio.file.Path root, String directory) throws IOException {
            var path = owned(root, directory, "sessions");
            if (!java.nio.file.Files.isRegularFile(path.resolve("conversation.jsonl"))) throw new IOException("Session history missing");
        }
        static void worktree(java.nio.file.Path root, String directory, String branch) throws IOException {
            var path = owned(root, directory, "worktrees");
            if (!java.nio.file.Path.of(com.study.worktree.GitHelper.repoTop(path)).toAbsolutePath().normalize().equals(path)
                    || !com.study.worktree.GitHelper.currentBranch(path).equals(branch)) throw new IOException("Saved worktree identity changed");
        }
    }
    @Override public void close() throws IOException {
        closed = true;
        compensation.shutdownNow();
        for (var endpoint : endpoints.values()) endpoint.runner().close();
        IOException failure = null;
        for (var endpoint : endpoints.values()) {
            try {
                if (endpoint.runner().awaitStopped(5000)) endpoint.store().close();
                else failure = new IOException("Member has not exited; session retained: " + endpoint.agent().workspace());
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); failure = new IOException(e); }
            catch (IOException e) { failure = e; }
        }
        if (failure != null) throw failure;
    }
}
