package com.study.task;

import java.util.Set;

public record BackgroundAgentState(String status, String result, String error, String terminalId, long ts) {
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "FAILED", "CANCELLED");

    public boolean terminal() {
        return status != null && TERMINAL.contains(status) && terminalId != null && !terminalId.isBlank();
    }
}
