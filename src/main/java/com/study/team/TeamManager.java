package com.study.team;

import com.study.agent.Agent;
import com.study.compact.SessionContext;
import com.study.subagent.Definition;
import com.study.task.Manager;
import com.study.team.mailbox.Mailbox;
import com.study.team.mailbox.Message;
import com.study.team.mailbox.MessageType;
import com.study.team.registry.AgentNameRegistry;
import com.study.team.tasks.Store;
import com.study.worktree.Worktree;
import com.study.worktree.WorktreeManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class TeamManager implements AutoCloseable {
    private final Object lock = new Object();
    private final Path workspace;
    private final WorktreeManager worktreeManager;
    private final Manager taskManager;
    private final AgentNameRegistry registry;
    private volatile TeamRepository repository;
    private volatile TeamCoordinator coordinator;
    private com.study.team.mailbox.Mailbox.Faults deliveryFaults = boundary -> {};
    void deliveryFaults(com.study.team.mailbox.Mailbox.Faults faults) { deliveryFaults = faults; }
    public Path repositoryProjectRoot() { return workspace; }
    /** Disable durably before cancellation; messages cannot re-enable this identity. */
    public void stopMember(String teamId, String agentId) throws IOException {
        repository().transact(teamId, before -> {
            var member = before.members().get(agentId);
            if (member == null) throw new TeamFailure("NOT_FOUND", "Member not found");
            var members = new LinkedHashMap<>(before.members());
            members.put(agentId, member.enabled(false));
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, before.tasks(), before.outbox()), null);
        });
        if (coordinator != null) coordinator.runner(agentId).ifPresent(com.study.team.runtime.AgentMailboxRunner::stop);
        finalizeStoppedTask(teamId, agentId);
    }
    public void stopTeam(String name) throws IOException {
        var snapshot = findSnapshot(name);
        repository().transact(snapshot.team().teamId(), before -> {
            var members = new LinkedHashMap<>(before.members());
            members.replaceAll((id, member) -> member.enabled(false));
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, before.tasks(), before.outbox()), null);
        });
        if (coordinator != null) for (var member : snapshot.members().values())
            coordinator.runner(member.agentId()).ifPresent(com.study.team.runtime.AgentMailboxRunner::stop);
        for (var member : snapshot.members().values()) finalizeStoppedTask(snapshot.team().teamId(), member.agentId());
    }
    private void finalizeStoppedTask(String teamId, String agentId) throws IOException {
        if (coordinator != null && coordinator.busy(agentId)) return;
        var snapshot = repository().read(teamId);
        var member = snapshot.members().get(agentId);
        if (member == null || member.role() != TeamRole.MEMBER) return;
        var task = snapshot.tasks().get(member.taskId());
        if (task == null || task.status() != com.study.team.tasks.Status.RUNNING || !agentId.equals(task.assignment().agentId())) return;
        String runId = member.lastRun() == null ? "stop_" + agentId : member.lastRun().runId();
        recordResult(teamId, new com.study.team.runtime.RunKey(runId, agentId,
                new com.study.team.runtime.TaskKey(task.id(), task.attempt()), com.study.team.runtime.RunPurpose.TASK),
                com.study.team.runtime.RunEnd.CANCELLED, "", "Stopped while waiting or interrupted");
    }
    public TeamSnapshot findSnapshot(String name) throws IOException {
        return repository().list().stream().filter(s -> s.team().teamName().equalsIgnoreCase(name)
                || s.team().teamId().equals(name)).findFirst().orElseThrow(() -> new TeamFailure("NOT_FOUND", "Team not found"));
    }
    public void enableLeadForUser(String sessionId) throws IOException {
        var binding = repository().bindingForSession(sessionId);
        if (binding.isEmpty()) return;
        repository().transact(binding.get().teamId(), before -> {
            var lead = before.members().get(binding.get().agentId());
            if (lead.enabled()) return new TeamMutation.Change<>(before, null);
            var members = new LinkedHashMap<>(before.members()); members.put(lead.agentId(), lead.enabled(true));
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, before.tasks(), before.outbox()), null);
        });
    }
    public String runtimeStatus(MemberState member) {
        var state = coordinator == null ? null : coordinator.runner(member.agentId()).map(com.study.team.runtime.AgentMailboxRunner::state).orElse(null);
        if (!member.enabled()) return state != null && state.activeRunId() != null ? "STOPPING" : "STOPPED";
        if (state != null && state.activeRunId() != null) return "RUNNING";
        if (state != null && state.lastOutcome() != null && state.lastOutcome().end() == com.study.team.runtime.RunEnd.WAITING_MESSAGE)
            return "WAITING_MESSAGE";
        return "IDLE";
    }
    private volatile com.study.permission.Mode currentMode = com.study.permission.Mode.DEFAULT;
    public void currentMode(com.study.permission.Mode mode) { currentMode = mode; }
    public com.study.permission.Mode effectiveMode(String saved) {
        return TeamAgentFactory.stricter(TeamAgentFactory.parseMode(saved), currentMode);
    }

    public TeamContext context(TeamBinding binding) throws IOException {
        var snapshot = repository().read(binding.teamId());
        var self = snapshot.members().get(binding.agentId());
        if (self == null || self.role() != binding.role()) throw new TeamFailure("ROLE_DENIED", "Team identity mismatch");
        var team = teamView(snapshot);
        return new TeamContext(this, team, team.member(self.agentId()).orElseThrow(),
                new Mailbox(repository(), binding.teamId()), new Store(team.configDir().resolve("tasks.json")), registry);
    }

    private Team teamView(TeamSnapshot snapshot) throws IOException {
        var state = snapshot.team();
        Path dir = repository().teamDir(state.teamId());
        return new Team(state.goal(), state.teamName(), state.leadId(), state.goal(), Instant.ofEpochMilli(state.createdAt()),
                BackendType.IN_PROCESS, dir, dir.resolve("team.json"), snapshot.members().values().stream().map(this::memberView).toList());
    }
    private TeammateInfo memberView(MemberState member) {
        return new TeammateInfo(member.name(), member.agentId(), member.definition(), member.model(), member.worktreePath(),
                member.branch(), BackendType.IN_PROCESS, "", coordinator != null && coordinator.busy(member.agentId()),
                TeamAgentFactory.parseMode(member.permissionMode()) == com.study.permission.Mode.PLAN, member.sessionDir());
    }

    public TeamBinding binding(com.study.agent.AgentInvocation caller) throws IOException {
        var repo = repository();
        if (!caller.subAgent()) return repo.bindingForSession(caller.sessionId())
                .orElseThrow(() -> new TeamFailure("TEAM_REQUIRED", "No active team for this primary session"));
        for (var snapshot : repo.list()) {
            var member = snapshot.members().get(caller.agentId());
            if (snapshot.team().status() == TeamStatus.OPEN && member != null)
                return new TeamBinding(snapshot.team().teamId(), member.agentId(), member.role());
        }
        throw new TeamFailure("TEAM_REQUIRED", "Agent is not in an active team");
    }

    private MemberState requireLead(TeamSnapshot snapshot, com.study.agent.AgentInvocation caller) throws TeamFailure {
        if (snapshot.team().status() != TeamStatus.OPEN) throw new TeamFailure("TEAM_CLOSED", "Team is closed");
        if (caller.subAgent() || !snapshot.team().leadId().equals(caller.agentId())
                || !snapshot.team().leadSessionId().equals(caller.sessionId()))
            throw new TeamFailure("ROLE_DENIED", "Only the bound Lead can perform this action");
        var lead = snapshot.members().get(snapshot.team().leadId());
        if (lead == null || !lead.enabled()) throw new TeamFailure("AGENT_STOPPED", "Lead is stopped");
        return lead;
    }
    public Message send(com.study.agent.AgentInvocation caller, String to, String content, String taskId) throws IOException {
        var binding = binding(caller);
        return repository().inspect(binding.teamId(), before -> {
            if (before.team().status() != TeamStatus.OPEN) throw new TeamFailure("TEAM_CLOSED", "Team is closed");
            var sender = before.members().get(caller.agentId());
            if (sender == null || sender.role() != binding.role()) throw new TeamFailure("ROLE_DENIED", "Sender identity mismatch");
            if (!sender.enabled()) throw new TeamFailure("AGENT_STOPPED", "Sender is stopped");
            var recipient = before.member(to).orElseThrow(() -> new TeamFailure("NOT_FOUND", "Recipient is not in this team"));
            if (!recipient.enabled()) throw new TeamFailure("AGENT_STOPPED", "Recipient is stopped");
            if (!recipient.creationState().equals("READY")) throw new TeamFailure("CONFLICT", "Recipient is not ready");
            if (taskId != null && !taskId.isBlank() && !before.tasks().containsKey(taskId))
                throw new TeamFailure("NOT_FOUND", "Task is not in this team");
            return new Mailbox(repository(), before.team().teamId()).enqueue("msg_" + java.util.UUID.randomUUID()
                    .toString().replace("-", ""), caller.agentId(), recipient.agentId(), MessageType.TEXT, "", content, Map.of(), taskId);
        });
    }

    public Map<String, Object> assign(com.study.agent.AgentInvocation caller, String taskId, int attempt,
                                      String assignee, String instruction) throws IOException {
        if (assignee == null || assignee.isBlank()) throw new TeamFailure("INVALID_ARGUMENT", "Assignee is required");
        var binding = binding(caller);
        var result = repository().transact(binding.teamId(), before -> {
            requireLead(before, caller);
            var task = before.tasks().get(taskId);
            if (task == null) throw new TeamFailure("NOT_FOUND", "Task not found");
            if (task.attempt() != attempt) throw new TeamFailure("CONFLICT", "Task attempt changed");
            if (task.assignment().agentId() != null && coordinator != null && coordinator.busy(task.assignment().agentId()))
                throw new TeamFailure("CONFLICT", "Previous task execution has not exited");
            var member = before.member(assignee).orElse(null);
            String name = member == null ? assignee.trim() : member.name();
            if (name.equalsIgnoreCase("lead")) throw new TeamFailure("INVALID_ARGUMENT", "Lead cannot be a teammate assignee");
            if (member != null) {
                if (member.role() != TeamRole.MEMBER || !member.taskId().equals(taskId))
                    throw new TeamFailure("CONFLICT", "Member is permanently bound to another task");
                if (!member.enabled()) throw new TeamFailure("AGENT_STOPPED", "Stopped members require a new assignee");
                if (!member.creationState().equals("READY") || coordinator == null || coordinator.runner(member.agentId()).isEmpty())
                    throw new TeamFailure("CONFLICT", "Member endpoint is unavailable");
                if (coordinator.busy(member.agentId())) throw new TeamFailure("CONFLICT", "Member is running");
            }
            for (var other : before.tasks().values()) if (!other.id().equals(taskId)
                    && other.assignment().memberName().equalsIgnoreCase(name)) throw new TeamFailure("CONFLICT", "Member owns another task");
            boolean retry = task.status() == com.study.team.tasks.Status.COMPLETED || task.status() == com.study.team.tasks.Status.FAILED;
            if (task.status() == com.study.team.tasks.Status.RUNNING) throw new TeamFailure("CONFLICT", "Task is still executing or waiting");
            int nextAttempt = attempt + (retry ? 1 : 0);
            var history = new ArrayList<>(task.results());
            var reviews = new ArrayList<>(task.reviews());
            if (retry) {
                if (task.result() != null) history.add(task.result());
                reviews.add(task.review());
            }
            var updated = new com.study.team.tasks.Task(task.id(), task.title(), task.description(), name,
                    com.study.team.tasks.Status.PENDING, task.blockedBy(), task.blocks(), task.createdAt(), System.currentTimeMillis(),
                    task.acceptanceCriteria(), new com.study.team.tasks.Assignment(name, member == null ? null : member.agentId()),
                    nextAttempt, com.study.team.tasks.Review.pending(nextAttempt), null, history, reviews, instruction);
            var taskMap = new LinkedHashMap<>(before.tasks()); taskMap.put(task.id(), updated);
            var output = new LinkedHashMap<String, Object>();
            output.put("taskId", taskId); output.put("attempt", nextAttempt); output.put("assignee", name);
            output.put("agentId", updated.assignment().agentId());
            output.put("dispatchStatus", member == null ? "AWAITING_AGENT" : "SCHEDULED");
            output.put("executionStatus", updated.status().name()); output.put("reviewStatus", updated.reviewStatus().name());
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), before.members(), taskMap, before.outbox()), output);
        });
        if (coordinator != null) {
            try { coordinator.scan(); } catch (IOException e) { System.err.println("Assignment committed; dispatch pending: " + e.getMessage()); }
        }
        return result;
    }

    public Map<String, Object> review(com.study.agent.AgentInvocation caller, String taskId, int attempt,
                                     com.study.team.tasks.ReviewStatus status, String feedback, List<String> evidence) throws IOException {
        if (status == null || status == com.study.team.tasks.ReviewStatus.PENDING || feedback == null || feedback.isBlank()
                || evidence == null || evidence.isEmpty() || evidence.stream().anyMatch(s -> s == null || s.isBlank()))
            throw new TeamFailure("INVALID_ARGUMENT", "A review requires PASSED/FAILED, feedback and evidence");
        return repository().transact(binding(caller).teamId(), before -> {
            requireLead(before, caller);
            var task = before.tasks().get(taskId);
            if (task == null) throw new TeamFailure("NOT_FOUND", "Task not found");
            if (task.attempt() != attempt || task.status() != com.study.team.tasks.Status.COMPLETED)
                throw new TeamFailure("CONFLICT", "Only the current completed attempt can be reviewed");
            var review = new com.study.team.tasks.Review(attempt, status, feedback, evidence, caller.agentId(), System.currentTimeMillis());
            var updated = new com.study.team.tasks.Task(task.id(), task.title(), task.description(), task.assignee(), task.status(),
                    task.blockedBy(), task.blocks(), task.createdAt(), System.currentTimeMillis(), task.acceptanceCriteria(),
                    task.assignment(), task.attempt(), review, task.result(), task.results(), task.reviews(), task.instruction());
            var taskMap = new LinkedHashMap<>(before.tasks()); taskMap.put(taskId, updated);
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), before.members(), taskMap, before.outbox()),
                    Map.<String, Object>of("taskId", taskId, "attempt", attempt, "executionStatus", task.status().name(),
                            "reviewStatus", status.name(), "feedback", feedback, "evidence", evidence, "updated", true));
        });
    }

    public Map<String, Object> finish(com.study.agent.AgentInvocation caller, String report, List<String> evidence) throws IOException {
        if (report == null || report.isBlank() || evidence == null || evidence.isEmpty()
                || evidence.stream().anyMatch(s -> s == null || s.isBlank()))
            throw new TeamFailure("INVALID_ARGUMENT", "Final report and integration evidence are required");
        return repository().transact(binding(caller).teamId(), before -> {
            requireLead(before, caller);
            var blockers = new ArrayList<String>();
            for (var task : before.tasks().values()) if (task.status() != com.study.team.tasks.Status.COMPLETED
                    || task.reviewStatus() != com.study.team.tasks.ReviewStatus.PASSED)
                blockers.add(task.id() + ": " + task.status() + "/" + task.reviewStatus());
            for (var member : before.members().values()) {
                if (!member.agentId().equals(caller.agentId()) && coordinator != null && coordinator.busy(member.agentId()))
                    blockers.add(member.name() + ": execution has not exited");
                if (member.creationState().equals("RESERVED")) blockers.add(member.name() + ": setup pending");
                if (!new Mailbox(repository(), before.team().teamId()).readUnread(member.agentId()).messages().isEmpty())
                    blockers.add(member.name() + ": pending inbox messages");
            }
            if (before.outbox().values().stream().anyMatch(n -> !n.dispatched())) blockers.add("Pending completion notifications");
            if (!blockers.isEmpty()) throw new TeamFailure("CONFLICT", "Team still has unfinished work", Map.of("blockers", blockers));
            return new TeamMutation.Change<>(new TeamSnapshot(before.team().finish(TeamStatus.COMPLETED, report, evidence),
                    before.members(), before.tasks(), before.outbox()), Map.<String, Object>of("teamId", before.team().teamId(),
                    "teamStatus", "COMPLETED", "teamContextDetached", true));
        });
    }

    public SpawnReservation reserveMember(com.study.agent.AgentInvocation caller, String teamName,
                                           String memberName) throws IOException {
        if (memberName == null || memberName.isBlank() || memberName.trim().equalsIgnoreCase("lead"))
            throw new TeamFailure("INVALID_ARGUMENT", "A non-Lead member name is required");
        String name = memberName.trim();
        var binding = binding(caller);
        return repository().transact(binding.teamId(), before -> {
            requireLead(before, caller);
            if (!before.team().teamName().equalsIgnoreCase(teamName)) throw new TeamFailure("NOT_FOUND", "Team name does not match the current team");
            var matches = before.tasks().values().stream().filter(t -> t.assignment().memberName().equalsIgnoreCase(name)).toList();
            if (matches.size() != 1) throw new TeamFailure("CONFLICT", "Preassign exactly one formal task before creating this member");
            var task = matches.getFirst();
            var previous = before.member(name).orElse(null);
            if (previous != null && !previous.creationState().equals("FAILED"))
                throw new TeamFailure("CONFLICT", "Member already exists");
            String id = previous == null ? "agent_" + java.util.UUID.randomUUID().toString().replace("-", "") : previous.agentId();
            if (previous != null && !previous.taskId().equals(task.id())) throw new TeamFailure("CONFLICT", "Member already owns another task");
            if (previous != null) Persistence.writeJson(repository().memberDir(binding.teamId(), id)
                    .resolve("setup-history").resolve("setup_" + java.util.UUID.randomUUID() + ".json"), previous);
            var member = new MemberState(id, name, TeamRole.MEMBER, task.id(), task.description(), "", "", "", "",
                    caller.mode().name(), List.of(), "", true, "RESERVED", null);
            var members = new LinkedHashMap<>(before.members()); members.put(id, member);
            var updated = new com.study.team.tasks.Task(task.id(), task.title(), task.description(), name, task.status(),
                    task.blockedBy(), task.blocks(), task.createdAt(), System.currentTimeMillis(), task.acceptanceCriteria(),
                    new com.study.team.tasks.Assignment(name, id), task.attempt(), task.review(), task.result(),
                    task.results(), task.reviews(), task.instruction());
            var taskMap = new LinkedHashMap<>(before.tasks()); taskMap.put(task.id(), updated);
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, taskMap, before.outbox()),
                    new SpawnReservation(before.team().teamId(), id, name, task.id(), task.attempt()));
        });
    }

    public void memberReady(SpawnReservation reservation, MemberState ready) throws IOException {
        repository().transact(reservation.teamId(), before -> {
            var reserved = before.members().get(reservation.agentId());
            if (before.team().status() != TeamStatus.OPEN || reserved == null || !reserved.creationState().equals("RESERVED")
                    || !reserved.enabled() || !ready.agentId().equals(reserved.agentId()) || !ready.taskId().equals(reserved.taskId())
                    || !ready.creationState().equals("READY")) throw new TeamFailure("CONFLICT", "Member reservation is no longer valid");
            var members = new LinkedHashMap<>(before.members()); members.put(ready.agentId(), ready);
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, before.tasks(), before.outbox()), null);
        });
    }
    private void setupResources(SpawnReservation reservation, Worktree worktree, Path session) throws IOException {
        repository().transact(reservation.teamId(), before -> {
            var old = before.members().get(reservation.agentId());
            if (old == null || !old.creationState().equals("RESERVED")) throw new IOException("Reservation changed");
            var updated = new MemberState(old.agentId(), old.name(), old.role(), old.taskId(), old.responsibility(),
                    session == null ? old.sessionDir() : session.toString(), worktree.path().toString(), worktree.branch(),
                    old.definition(), old.permissionMode(), old.allowedTools(), old.model(), old.enabled(), old.creationState(), old.lastRun());
            var members = new LinkedHashMap<>(before.members()); members.put(old.agentId(), updated);
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, before.tasks(), before.outbox()), null);
        });
    }

    public void memberFailed(SpawnReservation reservation, String error) throws IOException {
        repository().transact(reservation.teamId(), before -> {
            var reserved = before.members().get(reservation.agentId());
            if (reserved == null) throw new TeamFailure("NOT_FOUND", "Member reservation missing");
            var failure = new com.study.team.tasks.AttemptResult(reservation.attempt(), "spawn_" + reservation.agentId(),
                    "FAILED", "Member setup failed", List.of(), List.of(), error, System.currentTimeMillis());
            var failed = new MemberState(reserved.agentId(), reserved.name(), reserved.role(), reserved.taskId(),
                    reserved.responsibility(), reserved.sessionDir(), reserved.worktreePath(), reserved.branch(), reserved.definition(),
                    reserved.permissionMode(), reserved.allowedTools(), reserved.model(), false, "FAILED", failure);
            var members = new LinkedHashMap<>(before.members()); members.put(failed.agentId(), failed);
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, before.tasks(), before.outbox()), null);
        });
    }

    public TeamCoordinator coordinator() {
        synchronized (lock) {
            if (coordinator == null) { coordinator = new TeamCoordinator(this, taskManager); coordinator.startCompensation(); }
            return coordinator;
        }
    }

    public void recordStarted(String teamId, com.study.team.runtime.RunKey key) throws IOException {
        if (key.purpose() != com.study.team.runtime.RunPurpose.TASK) return;
        repository().transact(teamId, before -> {
            var task = before.tasks().get(key.task().taskId());
            if (before.team().status() != TeamStatus.OPEN || task == null || task.attempt() != key.task().attempt()
                    || !key.agentId().equals(task.assignment().agentId()) || !(task.status() == com.study.team.tasks.Status.PENDING
                    || task.status() == com.study.team.tasks.Status.RUNNING))
                throw new IOException("Task execution is no longer current");
            var member = before.members().get(key.agentId());
            if (member == null || !member.enabled()) throw new IOException("Agent stopped");
            var history = new ArrayList<>(task.results());
            if (task.result() != null) history.add(task.result());
            var updated = new com.study.team.tasks.Task(task.id(), task.title(), task.description(), task.assignee(),
                    com.study.team.tasks.Status.RUNNING, task.blockedBy(), task.blocks(), task.createdAt(),
                    System.currentTimeMillis(), task.acceptanceCriteria(), task.assignment(), task.attempt(), task.review(),
                    null, history, task.reviews(), task.instruction());
            var next = new LinkedHashMap<>(before.tasks()); next.put(task.id(), updated);
            var members = new LinkedHashMap<>(before.members());
            members.put(member.agentId(), member.withLastRun(new com.study.team.tasks.AttemptResult(task.attempt(), key.runId(),
                    "RUNNING", "", List.of(), List.of(), "", System.currentTimeMillis())));
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, next, before.outbox()), null);
        });
    }

    public boolean recordResult(String teamId, com.study.team.runtime.RunKey key,
                                com.study.team.runtime.RunEnd end, String report, String error) throws IOException {
        if (key.purpose() != com.study.team.runtime.RunPurpose.TASK) return false;
        if (end == com.study.team.runtime.RunEnd.WAITING_MESSAGE) {
            repository().transact(teamId, before -> {
                var member = before.members().get(key.agentId());
                var task = before.tasks().get(key.task().taskId());
                if (member == null || task == null || task.attempt() != key.task().attempt()
                        || !key.agentId().equals(task.assignment().agentId())) throw new IOException("Stale waiting result");
                if (member.lastRun() != null && !member.lastRun().runId().equals(key.runId())) throw new IOException("Stale run callback");
                var members = new LinkedHashMap<>(before.members());
                members.put(member.agentId(), member.withLastRun(new com.study.team.tasks.AttemptResult(task.attempt(), key.runId(),
                        end.name(), report, List.of(), List.of(), error, System.currentTimeMillis())));
                return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, before.tasks(), before.outbox()), null);
            });
            return false;
        }
        var repo = repository();
        return repo.transact(teamId, before -> {
            var task = before.tasks().get(key.task().taskId());
            if (task == null || task.attempt() != key.task().attempt()
                    || !key.agentId().equals(task.assignment().agentId())) throw new IOException("Stale task execution result");
            var executingMember = before.members().get(key.agentId());
            if (executingMember != null && executingMember.lastRun() != null
                    && !executingMember.lastRun().runId().equals(key.runId())
                    && executingMember.lastRun().attempt() == key.task().attempt()) throw new IOException("Stale run callback");
            if (task.result() != null) {
                if (task.result().runId().equals(key.runId())) return new TeamMutation.Change<>(before, false);
                throw new IOException("Task already has a terminal result");
            }
            if (!key.runId().matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) throw new IOException("Invalid run ID");
            Path artifact = repo.taskDir(teamId, task.id()).resolve("artifacts").resolve(Integer.toString(task.attempt()))
                    .resolve(key.runId() + "-report.md");
            Persistence.writeBytes(artifact, (report == null ? "" : report).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            var result = new com.study.team.tasks.AttemptResult(task.attempt(), key.runId(), end.name(), report,
                    List.of(artifact.toString()), List.of(), error, System.currentTimeMillis());
            var status = end == com.study.team.runtime.RunEnd.SUCCEEDED ? com.study.team.tasks.Status.COMPLETED
                    : com.study.team.tasks.Status.FAILED;
            var updated = new com.study.team.tasks.Task(task.id(), task.title(), task.description(), task.assignee(), status,
                    task.blockedBy(), task.blocks(), task.createdAt(), System.currentTimeMillis(), task.acceptanceCriteria(),
                    task.assignment(), task.attempt(), task.review(), result, task.results(), task.reviews(), task.instruction());
            var nextTasks = new LinkedHashMap<>(before.tasks()); nextTasks.put(task.id(), updated);
            var members = new LinkedHashMap<>(before.members());
            var member = members.get(key.agentId());
            if (member != null) members.put(member.agentId(), member.withLastRun(result)
                    .enabled(end != com.study.team.runtime.RunEnd.CANCELLED && member.enabled()));
            String messageId = "msg_" + java.util.UUID.nameUUIDFromBytes((teamId + ":" + task.id() + ":" + task.attempt()
                    + ":" + key.runId()).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-", "");
            var notification = new TeamEvent.Notification(messageId, key.agentId(), before.team().leadId(), task.id(),
                    "Task " + task.id() + " attempt " + task.attempt() + " execution " + status + "\nReport: " + artifact
                            + "\n" + result.report() + (result.error().isBlank() ? "" : "\nError: " + result.error()),
                    status == com.study.team.tasks.Status.COMPLETED ? "TASK_RESULT" : "TASK_FAILED", false);
            var outbox = new LinkedHashMap<>(before.outbox()); outbox.put(messageId, notification);
            return new TeamMutation.Change<>(new TeamSnapshot(before.team(), members, nextTasks, outbox), true);
        });
    }

    public int dispatchPending(String teamId) throws IOException {
        var repo = repository();
        int delivered = 0;
        for (var notification : repo.read(teamId).outbox().values()) {
            if (notification.dispatched()) continue;
            repo.transact(teamId, before -> {
                var current = before.outbox().get(notification.messageId());
                if (current == null || current.dispatched()) return new TeamMutation.Change<>(before, null);
                var recipient = before.members().get(current.to());
                if (before.team().status() != TeamStatus.OPEN || recipient == null || !recipient.enabled()) {
                    Persistence.writeJson(repo.teamDir(teamId).resolve("delivery-errors").resolve(current.messageId() + ".json"),
                            Map.of("notification", current, "reason", "Recipient disabled or team closed"));
                } else {
                    new Mailbox(repo, teamId).enqueue(current.messageId(), current.from(), current.to(),
                            MessageType.valueOf(current.kind()), "", current.content(), Map.of(), current.taskId());
                    deliveryFaults.check("notificationWritten");
                }
                var outbox = new LinkedHashMap<>(before.outbox());
                outbox.put(current.messageId(), new TeamEvent.Notification(current.messageId(), current.from(), current.to(),
                        current.taskId(), current.content(), current.kind(), true));
                return new TeamMutation.Change<>(new TeamSnapshot(before.team(), before.members(), before.tasks(), outbox), null);
            });
            delivered++;
        }
        return delivered;
    }

    public TeamRepository repository() throws IOException {
        var current = repository;
        if (current != null) return current;
        synchronized (lock) {
            if (repository == null) repository = new TeamRepository(workspace);
            return repository;
        }
    }

    /** All task inputs are validated before one authoritative transaction is committed. */
    public TeamResults.Created createTasks(String sessionId, String agentId, String goal,
                                           List<TeamRequests.TaskInput> inputs) throws IOException {
        if (sessionId == null || sessionId.isBlank() || agentId == null || agentId.isBlank())
            throw new IllegalArgumentException("Primary session identity is required");
        if (inputs == null || inputs.isEmpty()) throw new IllegalArgumentException("Tasks must not be empty");
        inputs = List.copyOf(inputs);
        synchronized (lock) {
            var repo = repository();
            var binding = repo.bindingForSession(sessionId);
            if (binding.isPresent()) {
                if (goal != null && !goal.isBlank()) throw new IllegalArgumentException("Goal cannot be replaced on append");
                var additions = inputs;
                return repo.transact(binding.get().teamId(), current -> {
                    if (!current.team().leadId().equals(agentId)) throw new TeamFailure("ROLE_DENIED", "Lead identity mismatch");
                    if (!current.members().get(agentId).enabled()) throw new TeamFailure("AGENT_STOPPED", "Lead is stopped");
                    var updated = addTasks(current, additions);
                    var added = updated.tasks().values().stream().filter(t -> !current.tasks().containsKey(t.id()))
                            .map(TeamResults.TaskSummary::of).toList();
                    return new TeamMutation.Change<>(updated, new TeamResults.Created(current.team().teamId(),
                            current.team().teamName(), agentId, false, added));
                });
            }
            if (goal == null || goal.isBlank()) throw new IllegalArgumentException("Goal is required for a new team");
            String teamId = "team_" + java.util.UUID.randomUUID().toString().replace("-", "");
            var state = new TeamState(1, teamId, teamId.replace('_', '-'), goal, agentId, sessionId,
                    workspace.toString(), TeamStatus.OPEN, 0, System.currentTimeMillis(), 0, "", List.of());
            var lead = new MemberState(agentId, "lead", TeamRole.LEAD, "", "Assign and review team work",
                    "", workspace.toString(), "", "", "default", List.of(), "", true, "READY", null);
            var initial = addTasks(new TeamSnapshot(state, Map.of(agentId, lead), Map.of(), Map.of()), inputs);
            var created = repo.create(initial);
            return new TeamResults.Created(teamId, state.teamName(), agentId, true,
                    created.tasks().values().stream().map(TeamResults.TaskSummary::of).toList());
        }
    }

    private TeamSnapshot addTasks(TeamSnapshot current, List<TeamRequests.TaskInput> inputs) {
        var assignments = new java.util.HashSet<String>();
        current.tasks().values().stream().map(t -> t.assignment().memberName())
                .filter(n -> !n.isBlank()).forEach(n -> assignments.add(n.toLowerCase(java.util.Locale.ROOT)));
        var next = new LinkedHashMap<>(current.tasks());
        for (var input : inputs) {
            if (!input.assignee().isBlank() && (!assignments.add(input.assignee().toLowerCase(java.util.Locale.ROOT))
                    || current.member(input.assignee()).isPresent()))
                throw new IllegalArgumentException("Member may only own one formal task: " + input.assignee());
            String taskId = "task_" + java.util.UUID.randomUUID().toString().replace("-", "");
            long now = System.currentTimeMillis();
            var task = new com.study.team.tasks.Task(taskId, input.title(), input.description(), input.assignee(),
                    com.study.team.tasks.Status.PENDING, List.of(), List.of(), now, now, input.acceptanceCriteria(),
                    new com.study.team.tasks.Assignment(input.assignee(), null), 1,
                    com.study.team.tasks.Review.pending(1), null, List.of(), List.of(), "");
            next.put(taskId, task);
        }
        return new TeamSnapshot(current.team(), current.members(), next, current.outbox());
    }

    @Override public void close() throws IOException {
        TeamCoordinator current;
        synchronized (lock) { current = coordinator; }
        if (current != null) current.close();
        synchronized (lock) { if (repository != null) repository.close(); }
    }

    public TeamManager(Path homeDir, Path workspace, WorktreeManager worktreeManager,
                       Manager taskManager, AgentNameRegistry registry) throws IOException {
        this.workspace = workspace == null ? Path.of("").toAbsolutePath().normalize() : workspace.toAbsolutePath().normalize();
        this.worktreeManager = worktreeManager;
        this.taskManager = taskManager;
        this.registry = registry == null ? new AgentNameRegistry() : registry;
        Path legacy = (homeDir == null ? Path.of(System.getProperty("user.home")) : homeDir).resolve(".code-agent/teams");
        if (!legacy.toAbsolutePath().normalize().equals(this.workspace.resolve(".code-agent/teams")) && Files.isDirectory(legacy))
            System.err.println("Legacy home teams retained without scheduling: " + legacy);
        taskManager.controlledStop(agentId -> {
            try {
                for (var snapshot : repository().list()) if (snapshot.members().containsKey(agentId)) {
                    stopMember(snapshot.team().teamId(), agentId); return;
                }
            } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
        });
    }

    public Optional<Team> get(String name) {
        try {
            for (var snapshot : repository().list()) if (snapshot.team().teamName().equalsIgnoreCase(name)
                    || snapshot.team().teamId().equals(name)) return Optional.of(teamView(snapshot));
            return Optional.empty();
        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
    }
    public List<Team> list() {
        try {
            var result = new ArrayList<Team>();
            for (var snapshot : repository().list()) result.add(teamView(snapshot));
            return List.copyOf(result);
        } catch (IOException e) { throw new java.io.UncheckedIOException(e); }
    }
    /** Manual archival detaches an inactive team but retains all sessions and worktrees. */
    public void delete(String name, boolean force) throws IOException {
        var snapshot = findSnapshot(name);
        if (snapshot.team().status() == TeamStatus.OPEN && !force) throw new IOException("Open team: use /team stop or --force to archive; artifacts are retained");
        stopTeam(name);
        for (var member : snapshot.members().values()) if (coordinator != null && coordinator.busy(member.agentId()))
            throw new IOException("Member is still stopping; retry archival after exit: " + member.name());
        repository().transact(snapshot.team().teamId(), before -> new TeamMutation.Change<>(
                new TeamSnapshot(before.team().status() == TeamStatus.COMPLETED ? before.team() : before.team().finish(TeamStatus.STOPPED,
                        "Manually archived; artifacts retained", List.of()), before.members(), before.tasks(), before.outbox()), null));
        if (coordinator != null) for (var member : snapshot.members().values()) coordinator.stopAndRelease(member.agentId());
    }
    public static boolean hasSavedTeams(Path project) {
        Path root = project.resolve(".code-agent/teams");
        if (!Files.isDirectory(root)) return false;
        try (var paths = Files.list(root)) { return paths.anyMatch(Files::isDirectory); }
        catch (IOException e) { return true; }
    }

    public Spawned spawnTeammate(Team team, Agent parent, Definition definition, String memberName,
                                 String prompt, List<String> baseAllowed) throws Exception {
        var reservation = reserveMember(parent.invocation(), team.sanitizedName(), memberName);
        com.study.team.session.TeamSessionStore store = null;
        Worktree wt = null;
        boolean registered = false;
        try {
            if (worktreeManager == null) throw new IOException("WorktreeManager is unavailable");
            if (com.study.worktree.GitHelper.hasUncommittedChanges(workspace))
                throw new TeamFailure("CONFLICT", "Parent workspace has uncommitted changes; cannot provide a consistent team worktree");
            var retained = worktreeManager.get("team-" + reservation.agentId());
            wt = retained.isPresent() ? retained.get() : worktreeManager.create("team-" + reservation.agentId(), "HEAD", false);
            setupResources(reservation, wt, null);
            var session = SessionContext.create(workspace);
            setupResources(reservation, wt, session.sessionDir());
            store = com.study.team.session.TeamSessionStore.create(session.sessionDir(), parent.client().model());
            var task = repository().read(reservation.teamId()).tasks().get(reservation.taskId());
            store.conversation().addUserMessage("Formal task: " + task.title() + "\n" + task.description()
                    + "\nAcceptance: " + task.acceptanceCriteria() + "\nAdditional instruction: " + prompt);
            var mode = TeamAgentFactory.effectiveMode(parent.invocation().mode(), definition);
            var ready = new MemberState(reservation.agentId(), reservation.memberName(), TeamRole.MEMBER, task.id(),
                    task.description(), session.sessionDir().toString(), wt.path().toString(), wt.branch(), definition.name(),
                    mode.name(), TeamAgentFactory.memberTools(baseAllowed), parent.client().model(), true, "READY", null);
            String savedPrompt = definition.isFork() || definition.systemPrompt().isBlank() ? parent.systemPrompt() : definition.systemPrompt();
            Persistence.writeJson(repository().memberDir(reservation.teamId(), reservation.agentId()).resolve("launch.json"),
                    new TeamLaunch(1, definition, savedPrompt));
            var child = new TeamAgentFactory(this).build(parent, definition, ready, store);
            coordinator().register(reservation.teamId(), ready, child, store, mode);
            registered = true;
            memberReady(reservation, ready);
            child.setTeamContext(context(new TeamBinding(reservation.teamId(), ready.agentId(), TeamRole.MEMBER)));
            coordinator().startPrepared(ready.agentId());
            return new Spawned(memberView(ready), wt);
        } catch (Exception e) {
            if (registered) coordinator().stopAndRelease(reservation.agentId());
            else if (store != null) store.close();
            memberFailed(reservation, e.toString());
            throw e;
        }
    }

    public record Spawned(TeammateInfo info, Worktree worktree) {}
}
