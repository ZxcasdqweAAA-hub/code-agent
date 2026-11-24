package com.study.team;

public record TeammateInfo(
        String name,
        String agentId,
        String agentType,
        String model,
        String worktreePath,
        String branch,
        BackendType backendType,
        String paneId,
        Boolean isActive,
        boolean planModeRequired,
        String sessionDir
) {
    public TeammateInfo {
        name = name == null ? "" : name;
        agentId = agentId == null ? "" : agentId;
        agentType = agentType == null ? "" : agentType;
        model = model == null ? "" : model;
        worktreePath = worktreePath == null ? "" : worktreePath;
        branch = branch == null ? "" : branch;
        backendType = backendType == null ? BackendType.IN_PROCESS : backendType;
        paneId = paneId == null ? "" : paneId;
        sessionDir = sessionDir == null ? "" : sessionDir;
    }
}
