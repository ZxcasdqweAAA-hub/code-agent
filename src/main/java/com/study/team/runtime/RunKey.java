package com.study.team.runtime;
public record RunKey(String runId, String agentId, TaskKey task, RunPurpose purpose) {
    public RunKey {
        if (runId == null || runId.isBlank() || agentId == null || agentId.isBlank() || purpose == null)
            throw new IllegalArgumentException("Invalid run key");
        if (purpose == RunPurpose.TASK && task == null) throw new IllegalArgumentException("Task run requires task key");
    }
}
