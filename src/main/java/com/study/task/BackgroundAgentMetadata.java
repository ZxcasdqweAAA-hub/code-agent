package com.study.task;

import com.study.permission.Mode;
import java.util.List;

public record BackgroundAgentMetadata(int schemaVersion, String agentId, String parentSessionId,
        String parentToolCallId, String name, String task, boolean fork, boolean background,
        String workspace, String worktreeName, String subagentType, String systemPrompt,
        List<String> allowedTools, Mode mode, int maxTurns, boolean dontAsk, String model, long createdAt,
        String parentWorkspace) {
    public BackgroundAgentMetadata(int schemaVersion, String agentId, String parentSessionId,
            String parentToolCallId, String name, String task, boolean fork, boolean background,
            String workspace, String worktreeName, String subagentType, String systemPrompt,
            List<String> allowedTools, Mode mode, int maxTurns, boolean dontAsk, String model, long createdAt) {
        this(schemaVersion, agentId, parentSessionId, parentToolCallId, name, task, fork, background,
                workspace, worktreeName, subagentType, systemPrompt, allowedTools, mode, maxTurns, dontAsk,
                model, createdAt, null);
    }
    public BackgroundAgentMetadata {
        allowedTools = List.copyOf(allowedTools);
    }
}
