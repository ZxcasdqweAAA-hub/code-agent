package com.study.tool;

import com.study.team.TeamContext;

import java.nio.file.Path;
import java.util.Optional;

public record ToolContext(Optional<Path> cwd, Optional<TeamContext> team,
                          Optional<com.study.agent.AgentInvocation> invocation,
                          Optional<com.study.team.runtime.TeamRunControl> runControl, String toolCallId) {
    public ToolContext {
        cwd = cwd == null ? Optional.empty() : cwd.map(path -> path.toAbsolutePath().normalize());
        team = team == null ? Optional.empty() : team;
        invocation = invocation == null ? Optional.empty() : invocation;
        runControl = runControl == null ? Optional.empty() : runControl;
        toolCallId = toolCallId == null ? "" : toolCallId;
    }
    public ToolContext(Optional<Path> cwd, Optional<TeamContext> team) {
        this(cwd, team, Optional.empty(), Optional.empty(), "");
    }

    public static ToolContext root() {
        return new ToolContext(Optional.empty(), Optional.empty());
    }

    public static ToolContext withCwd(Path dir) {
        return root().withCwdInstance(dir);
    }

    public ToolContext withCwdInstance(Path dir) {
        return new ToolContext(Optional.ofNullable(dir), team, invocation, runControl, toolCallId);
    }

    public ToolContext withTeam(TeamContext teamContext) {
        return new ToolContext(cwd, Optional.ofNullable(teamContext), invocation, runControl, toolCallId);
    }
    public ToolContext withInvocation(com.study.agent.AgentInvocation value) {
        return new ToolContext(cwd, team, Optional.ofNullable(value), runControl, toolCallId);
    }
    public ToolContext withRunControl(com.study.team.runtime.TeamRunControl control, String callId) {
        return new ToolContext(cwd, team, invocation, Optional.ofNullable(control), callId);
    }

    public Path resolvePath(String path) {
        Path base = cwd.orElseGet(() -> Path.of("").toAbsolutePath().normalize());
        if (path == null || path.isBlank()) {
            return base;
        }
        Path raw = Path.of(path);
        return raw.isAbsolute() ? raw.toAbsolutePath().normalize() : base.resolve(raw).normalize();
    }
}
