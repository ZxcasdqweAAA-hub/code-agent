package com.study.tool;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

public final class SkillTool implements Tool {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String name;
    private final String description;
    private final Map<String, Object> schema;
    private final List<String> command;
    private final Path baseDir;

    private SkillTool(String name, String description, Map<String, Object> schema, List<String> command, Path baseDir) {
        this.name = name;
        this.description = description == null ? "" : description;
        this.schema = schema == null ? Map.of("type", "object", "properties", Map.of()) : Map.copyOf(schema);
        this.command = command == null ? List.of() : List.copyOf(command);
        this.baseDir = baseDir == null ? Path.of("").toAbsolutePath().normalize() : baseDir.toAbsolutePath().normalize();
    }

    public static SkillTool fromSpec(String name, String description, String schemaJson, List<String> command, Path baseDir) {
        try {
            Map<String, Object> schema = JSON.readValue(schemaJson, new TypeReference<>() {
            });
            return new SkillTool(name, description, schema, command, baseDir);
        } catch (Exception e) {
            return new SkillTool(name, description, Map.of("type", "object", "properties", Map.of()), command, baseDir);
        }
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String description() {
        return description;
    }

    @Override
    public Map<String, Object> schema() {
        return schema;
    }

    @Override
    public boolean readOnly() {
        return false;
    }

    @Override
    public ToolExecutionResult execute(Map<String, Object> args) {
        if (command.isEmpty()) {
            return ToolExecutionResult.error("skill tool command is empty");
        }
        try {
            ProcessBuilder builder = new ProcessBuilder(command).directory(baseDir.toFile()).redirectErrorStream(true);
            Process process = builder.start();
            try (var stdin = process.getOutputStream()) {
                stdin.write(JSON.writeValueAsBytes(args == null ? Map.of() : args));
            }
            boolean done = process.waitFor(ToolRegistry.DEFAULT_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!done) {
                process.destroyForcibly();
                return ToolExecutionResult.error("skill tool timed out: " + name);
            }
            if (process.exitValue() != 0) {
                return ToolExecutionResult.error("[exit " + process.exitValue() + "] " + output);
            }
            return ToolExecutionResult.ok(output.stripTrailing());
        } catch (Exception e) {
            return ToolExecutionResult.error("skill tool failed: " + e.getMessage());
        }
    }
}
