package com.study.team;

import com.study.agent.Agent;
import com.study.hook.HookRuntime;
import com.study.permission.Mode;
import com.study.subagent.Definition;
import com.study.team.session.TeamSessionStore;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/** Configuration may be inherited; reminders, once-only hooks and conversations never are. */
public final class TeamAgentFactory {
    private final TeamManager manager;
    public TeamAgentFactory(TeamManager manager) { this.manager = manager; }

    public Agent build(Agent parent, Definition definition, MemberState member, TeamSessionStore store) throws IOException {
        String base = definition.isFork() || definition.systemPrompt().isBlank() ? parent.systemPrompt() : definition.systemPrompt();
        return build(parent, definition, member, store, base);
    }
    public Agent build(Agent parent, Definition definition, MemberState member, TeamSessionStore store, String base) throws IOException {
        var child = new Agent(parent.client(), parent.registry(), parent.version(), parent.permissions(), null,
                base, null, null, member.allowedTools(), parent.hookEngine(), new HookRuntime(),
                definition.maxTurns(), false, true, definition.name(), Path.of(member.worktreePath()),
                store.directory().getFileName().toString());
        child.setTeamContext(manager.context(new TeamBinding(findTeam(member.agentId()), member.agentId(), TeamRole.MEMBER)));
        child.setRunMode(parseMode(member.permissionMode()));
        return child;
    }
    private String findTeam(String agentId) throws IOException {
        return manager.repository().list().stream().filter(s -> s.members().containsKey(agentId)).findFirst()
                .orElseThrow(() -> new IOException("Member team is missing")).team().teamId();
    }
    public static Mode parseMode(String value) {
        if ("plan".equalsIgnoreCase(value)) return Mode.PLAN;
        try { return Mode.valueOf(value); }
        catch (IllegalArgumentException e) { return Mode.parseConfigurable(value).orElse(Mode.DEFAULT); }
    }
    public static Mode stricter(Mode first, Mode second) { return rank(first) >= rank(second) ? first : second; }
    private static int rank(Mode mode) {
        return switch (mode) { case PLAN -> 3; case DEFAULT -> 2; case ACCEPT_EDITS -> 1; case BYPASS_PERMISSIONS -> 0; };
    }
    public static Mode effectiveMode(Mode parent, Definition definition) {
        if (definition.permissionMode().equalsIgnoreCase("inherit")) return parent;
        return stricter(parent, parseMode(definition.permissionMode()));
    }
    public static List<String> memberTools(List<String> filtered) {
        return filtered.stream().filter(name -> !Set.of("Agent", "TaskCreate", "TaskUpdate", "TeamCreate", "TeamDelete")
                .contains(name)).distinct().toList();
    }
}
