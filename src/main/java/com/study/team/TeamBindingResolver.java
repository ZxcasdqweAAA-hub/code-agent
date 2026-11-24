package com.study.team;
import java.io.IOException;
import java.util.Optional;
public final class TeamBindingResolver {
    private final TeamRepository repository;
    public TeamBindingResolver(TeamRepository repository) { this.repository = repository; }
    public Optional<TeamBinding> forSession(String sessionId) throws IOException {
        if (sessionId == null || sessionId.isBlank()) return Optional.empty();
        return repository.bindingForSession(sessionId);
    }
    public Optional<TeamBinding> forMember(String teamId, String agentId) throws IOException {
        return repository.memberBinding(teamId, agentId);
    }
}
