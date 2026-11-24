package com.study.team.tasks;
import java.util.List;
public record AttemptResult(int attempt, String runId, String reason, String report,
                            List<String> artifacts, List<String> evidence, String error, long at) {
    public AttemptResult {
        if (attempt < 1 || runId == null || runId.isBlank() || reason == null || reason.isBlank())
            throw new IllegalArgumentException("Invalid execution result");
        artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        report = report == null ? "" : report;
        error = error == null ? "" : error;
    }
}
