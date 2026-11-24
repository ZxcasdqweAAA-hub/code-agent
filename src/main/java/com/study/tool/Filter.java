package com.study.tool;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class Filter {
    public static final List<String> ALL_AGENT_DISALLOWED_TOOLS = List.of("Agent");
    public static final List<String> CUSTOM_AGENT_DISALLOWED_TOOLS = List.of();
    public static final List<String> ASYNC_AGENT_ALLOWED_TOOLS = List.of(
            "ReadFile", "WriteFile", "EditFile", "Bash", "Glob", "Grep", "ToolSearch"
    );

    private Filter() {
    }

    public record FilterParams(
            List<String> all,
            int source,
            boolean background,
            List<String> allowed,
            List<String> disallowed
    ) {
        public FilterParams {
            all = all == null ? List.of() : List.copyOf(all);
            allowed = allowed == null ? List.of() : List.copyOf(allowed);
            disallowed = disallowed == null ? List.of() : List.copyOf(disallowed);
        }
    }

    public static List<String> applyAgentToolFilter(FilterParams params) {
        List<String> result = new ArrayList<>(params.all());
        removeAll(result, ALL_AGENT_DISALLOWED_TOOLS);
        if (params.source() >= 2) {
            removeAll(result, CUSTOM_AGENT_DISALLOWED_TOOLS);
        }
        if (params.background()) {
            Set<String> allowedBackground = normalized(ASYNC_AGENT_ALLOWED_TOOLS);
            result.removeIf(name -> !allowedBackground.contains(key(name)) && !isMcpOrSkill(name));
        }
        removeAll(result, params.disallowed());
        if (!params.allowed().isEmpty()) {
            Set<String> whitelist = normalized(params.allowed());
            result.removeIf(name -> !whitelist.contains(key(name)));
        }
        return List.copyOf(result);
    }

    static boolean isMcpOrSkill(String name) {
        String key = key(name);
        return key.startsWith("mcp__") || key.startsWith("skill:");
    }

    private static void removeAll(List<String> values, List<String> removals) {
        Set<String> remove = normalized(removals);
        values.removeIf(name -> remove.contains(key(name)));
    }

    private static Set<String> normalized(List<String> values) {
        Set<String> out = new HashSet<>();
        for (String value : values) {
            out.add(key(value));
        }
        return out;
    }

    private static String key(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }
}
