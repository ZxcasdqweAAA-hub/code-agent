package com.study.team.runtime;
public record TaskKey(String taskId, int attempt) {
    public TaskKey { if (taskId == null || taskId.isBlank() || attempt < 1) throw new IllegalArgumentException("Invalid task key"); }
}
