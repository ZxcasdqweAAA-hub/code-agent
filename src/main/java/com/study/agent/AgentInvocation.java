package com.study.agent;
import com.study.permission.Mode;
import java.nio.file.Path;
public record AgentInvocation(String sessionId, String agentId, boolean subAgent, Path projectRoot, Mode mode) {
    public AgentInvocation {
        sessionId = sessionId == null ? "" : sessionId;
        if (agentId == null || agentId.isBlank()) throw new IllegalArgumentException("Agent identity is required");
        projectRoot = projectRoot.toAbsolutePath().normalize();
        mode = mode == null ? Mode.DEFAULT : mode;
    }
}
