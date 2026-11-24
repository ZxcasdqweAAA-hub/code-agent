package com.study.team.tasks;

public enum Status {
    PENDING,
    RUNNING,
    FAILED,
    // Legacy store adapters; retired from model-facing task updates.
    IN_PROGRESS,
    COMPLETED,
    BLOCKED
}
