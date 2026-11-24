package com.study.team;
import com.study.team.tasks.AttemptResult;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
public record MemberState(String agentId, String name, TeamRole role, String taskId, String responsibility,
                          String sessionDir, String worktreePath, String branch, String definition,
                          String permissionMode, List<String> allowedTools, String model,
                          boolean enabled, String creationState, AttemptResult lastRun) {
    public MemberState {
        Objects.requireNonNull(agentId); Objects.requireNonNull(name); Objects.requireNonNull(role);
        if (name.isBlank()) throw new IllegalArgumentException("Member name is empty");
        taskId = taskId == null ? "" : taskId;
        if (role == TeamRole.MEMBER && taskId.isBlank()) throw new IllegalArgumentException("Member requires a task");
        responsibility = responsibility == null ? "" : responsibility;
        sessionDir = sessionDir == null ? "" : sessionDir;
        worktreePath = worktreePath == null ? "" : worktreePath;
        branch = branch == null ? "" : branch;
        definition = definition == null ? "" : definition;
        permissionMode = permissionMode == null ? "default" : permissionMode;
        allowedTools = List.copyOf(allowedTools == null ? List.of() : allowedTools);
        model = model == null ? "" : model;
        creationState = creationState == null ? "RESERVED" : creationState;
    }
    public String normalizedName() { return name.toLowerCase(Locale.ROOT); }
    public MemberState enabled(boolean value) {
        return new MemberState(agentId, name, role, taskId, responsibility, sessionDir, worktreePath,
                branch, definition, permissionMode, allowedTools, model, value, creationState, lastRun);
    }
    public MemberState withLastRun(AttemptResult result) {
        return new MemberState(agentId, name, role, taskId, responsibility, sessionDir, worktreePath,
                branch, definition, permissionMode, allowedTools, model, enabled, creationState, result);
    }
}
