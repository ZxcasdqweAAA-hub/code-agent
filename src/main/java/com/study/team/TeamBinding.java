package com.study.team;
import java.util.Objects;
public record TeamBinding(String teamId, String agentId, TeamRole role) {
    public TeamBinding {
        Objects.requireNonNull(teamId); Objects.requireNonNull(agentId); Objects.requireNonNull(role);
    }
}
