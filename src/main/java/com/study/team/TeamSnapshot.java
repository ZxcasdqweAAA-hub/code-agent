package com.study.team;
import com.study.team.tasks.Task;
import java.util.*;
public record TeamSnapshot(TeamState team, Map<String, MemberState> members, Map<String, Task> tasks,
                           Map<String, TeamEvent.Notification> outbox) {
    public TeamSnapshot {
        Objects.requireNonNull(team);
        members = immutable(members); tasks = immutable(tasks); outbox = immutable(outbox);
        var names = new HashSet<String>();
        for (var entry : members.entrySet()) {
            var member = entry.getValue();
            if (!entry.getKey().equals(member.agentId()) || !names.add(member.normalizedName()))
                throw new IllegalArgumentException("Duplicate member identity");
            if (member.role() == TeamRole.MEMBER && !tasks.containsKey(member.taskId()))
                throw new IllegalArgumentException("Member task is missing");
        }
        for (var entry : tasks.entrySet()) {
            if (!entry.getKey().equals(entry.getValue().id())) throw new IllegalArgumentException("Task ID mismatch");
        }
    }
    private static <T> Map<String, T> immutable(Map<String, T> values) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(values == null ? Map.of() : values));
    }
    public TeamSnapshot revision(long revision) { return new TeamSnapshot(team.revision(revision), members, tasks, outbox); }
    public Optional<MemberState> member(String nameOrId) {
        return members.values().stream().filter(m -> m.agentId().equals(nameOrId) || m.name().equalsIgnoreCase(nameOrId)
                || "lead".equalsIgnoreCase(nameOrId) && m.role() == TeamRole.LEAD).findFirst();
    }
}
