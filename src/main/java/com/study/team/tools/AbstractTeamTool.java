package com.study.team.tools;

import com.study.team.TeamContext;
import com.study.tool.Tool;
import com.study.tool.ToolContext;
import com.study.tool.ToolExecutionResult;

import java.util.Map;

abstract class AbstractTeamTool implements Tool {
    private final com.study.team.TeamManager manager;
    protected AbstractTeamTool() { this(null); }
    protected AbstractTeamTool(com.study.team.TeamManager manager) { this.manager = manager; }
    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    protected com.study.team.TeamManager manager(ToolContext context) throws com.study.team.TeamFailure {
        if (manager != null) return manager;
        var team = requireTeam(context);
        if (team != null) return team.manager();
        throw new com.study.team.TeamFailure("TEAM_REQUIRED", "Team runtime is unavailable");
    }
    protected com.study.agent.AgentInvocation caller(ToolContext context) throws com.study.team.TeamFailure {
        if (context == null || context.invocation().isEmpty()) throw new com.study.team.TeamFailure("TEAM_REQUIRED", "Runtime identity is required");
        return context.invocation().get();
    }
    protected ToolExecutionResult json(Object value) throws java.io.IOException { return ToolExecutionResult.ok(JSON.writeValueAsString(value)); }
    protected ToolExecutionResult failure(Exception error) {
        String code = error instanceof com.study.team.TeamFailure f ? f.code()
                : error instanceof IllegalArgumentException ? "INVALID_ARGUMENT" : "PERSISTENCE_ERROR";
        var details = error instanceof com.study.team.TeamFailure f ? f.details() : Map.of();
        try { return ToolExecutionResult.error(JSON.writeValueAsString(Map.of("error",Map.of("code",code,
                "message", error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(),"details",details)))); }
        catch (java.io.IOException impossible) { throw new IllegalStateException(impossible); }
    }
    protected String string(Map<String,Object> args,String key,boolean required) {
        Object value=args.get(key);
        if (value == null && !required) return "";
        if (!(value instanceof String text) || required && text.isBlank()) throw new IllegalArgumentException(key+" must be a nonempty string");
        return (String)value;
    }
    protected java.util.List<String> strings(Object value) {
        if (!(value instanceof java.util.List<?> list) || list.isEmpty()
                || list.stream().anyMatch(v -> !(v instanceof String s) || s.isBlank())) throw new IllegalArgumentException("Expected a nonempty string array");
        return list.stream().map(String.class::cast).toList();
    }
    protected int attempt(Map<String,Object> args) {
        Object value=args.get("attempt");
        if (!(value instanceof Integer || value instanceof Long) || ((Number)value).longValue()<1
                || ((Number)value).longValue()>Integer.MAX_VALUE) throw new IllegalArgumentException("attempt must be a positive integer");
        return ((Number)value).intValue();
    }
    protected void fields(Map<String,Object> args,String... allowed) {
        if (!java.util.Set.of(allowed).containsAll(args.keySet())) throw new IllegalArgumentException("Unknown tool argument");
    }
    @Override
    public boolean teamOnly() {
        return true;
    }

    @Override
    public final ToolExecutionResult execute(Map<String, Object> args) {
        return ToolExecutionResult.error(name() + " requires team context");
    }

    protected TeamContext requireTeam(ToolContext context) {
        return context == null || context.team().isEmpty()
                ? null
                : context.team().get();
    }
}
