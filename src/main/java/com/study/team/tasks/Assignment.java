package com.study.team.tasks;
public record Assignment(String memberName, String agentId) {
    public Assignment { memberName = memberName == null ? "" : memberName; }
}
