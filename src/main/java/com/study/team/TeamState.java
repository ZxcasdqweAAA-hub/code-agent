package com.study.team;
import java.util.List;
import java.util.Objects;
public record TeamState(int schemaVersion, String teamId, String teamName, String goal,
                        String leadId, String leadSessionId, String projectRoot, TeamStatus status,
                        long revision, long createdAt, long finishedAt, String report, List<String> evidence) {
    public TeamState {
        if (schemaVersion != 1 || revision < 0) throw new IllegalArgumentException("Invalid team version");
        Objects.requireNonNull(teamId); Objects.requireNonNull(teamName); Objects.requireNonNull(goal);
        Objects.requireNonNull(leadId); Objects.requireNonNull(leadSessionId);
        Objects.requireNonNull(projectRoot); Objects.requireNonNull(status);
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        report = report == null ? "" : report;
    }
    public TeamState revision(long next) {
        return new TeamState(schemaVersion, teamId, teamName, goal, leadId, leadSessionId, projectRoot,
                status, next, createdAt, finishedAt, report, evidence);
    }
    public TeamState finish(TeamStatus next, String report, List<String> evidence) {
        return new TeamState(schemaVersion, teamId, teamName, goal, leadId, leadSessionId, projectRoot,
                next, revision, createdAt, System.currentTimeMillis(), report, evidence);
    }
}
