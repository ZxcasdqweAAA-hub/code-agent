package com.study.tool;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public class ToolSearchTool implements Tool {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final String DESCRIPTION = """
            Search for and load deferred tools that are not immediately available in the current tool list.

            Query forms:
            - "select:ToolName,AnotherTool" loads exact tools by name.
            - "keyword search" searches deferred tool names and descriptions.

            Use this before calling a deferred tool whose schema has not been loaded yet.
            """.strip();

    private final ToolRegistry registry;
    private final String protocol;

    public ToolSearchTool(ToolRegistry registry) {
        this(registry, "openai");
    }

    public ToolSearchTool(ToolRegistry registry, String protocol) {
        this.registry = registry;
        this.protocol = protocol;
    }

    @Override
    public String name() {
        return "ToolSearch";
    }

    @Override
    public String description() {
        return DESCRIPTION;
    }

    @Override
    public Map<String, Object> schema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "query", Map.of(
                                "type", "string",
                                "description", "Query to find deferred tools. Use \"select:Name1,Name2\" for direct selection."),
                        "max_results", Map.of(
                                "type", "integer",
                                "description", "Maximum keyword search results to return.",
                                "default", 5)),
                "required", List.of("query"));
    }

    @Override
    public boolean readOnly() {
        return true;
    }

    @Override
    public boolean isSystem() {
        return true;
    }

    @Override
    public ToolExecutionResult execute(Map<String, Object> args) {
        String query = stringArg(args, "query", "");
        if (query.isBlank()) {
            return ToolExecutionResult.error("query is required");
        }

        int maxResults = intArg(args, "max_results", 5);
        List<Map<String, Object>> schemas;
        if (query.startsWith("select:")) {
            List<String> names = Arrays.stream(query.substring("select:".length()).split(","))
                    .map(String::trim)
                    .filter(s -> !s.isBlank())
                    .toList();
            schemas = registry.findDeferredByNames(names, protocol);
        } else {
            schemas = registry.searchDeferred(query, maxResults, protocol);
        }

        if (schemas.isEmpty()) {
            String available = registry.getDeferredTools().stream()
                    .map(Tool::name)
                    .collect(Collectors.joining(", "));
            return ToolExecutionResult.ok("No matching deferred tools found for query \"" + query
                    + "\". Available deferred tools: " + available);
        }

        for (Map<String, Object> schema : schemas) {
            Object name = schema.get("name");
            if (name instanceof String s) {
                registry.markDiscovered(s);
            }
        }

        try {
            return ToolExecutionResult.ok("Loaded " + schemas.size()
                    + " deferred tool(s). Their schemas will be available in subsequent requests.\n\n"
                    + JSON.writeValueAsString(schemas));
        } catch (JsonProcessingException e) {
            return ToolExecutionResult.error("Error serializing tool schemas: " + e.getMessage());
        }
    }

    private static String stringArg(Map<String, Object> args, String key, String fallback) {
        Object value = args == null ? null : args.get(key);
        return value instanceof String s ? s : fallback;
    }

    private static int intArg(Map<String, Object> args, String key, int fallback) {
        Object value = args == null ? null : args.get(key);
        if (value instanceof Number n) {
            return Math.max(1, Math.min(n.intValue(), 20));
        }
        return fallback;
    }
}
