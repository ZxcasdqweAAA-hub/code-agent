package com.study.team;

import com.study.team.mailbox.Mailbox;
import com.study.team.registry.AgentNameRegistry;
import com.study.team.tasks.Store;

public record TeamContext(
        TeamManager manager,
        Team team,
        TeammateInfo self,
        Mailbox mailbox,
        Store tasks,
        AgentNameRegistry registry
) {
    public boolean lead() {
        return self != null && team != null && team.leadAgentId().equals(self.agentId());
    }
}
