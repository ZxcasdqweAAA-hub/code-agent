package com.study.tool;

import com.study.skills.ActiveSkills;
import com.study.skills.Catalog;
import com.study.skills.Skill;
import com.study.skills.SkillParser;
import com.study.skills.ToolSpec;

import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class LoadSkillTool implements Tool {
    private final Catalog catalog;
    private final ActiveSkills active;
    private final ToolRegistry registry;

    public LoadSkillTool(Catalog catalog, ActiveSkills active, ToolRegistry registry) {
        this.catalog = catalog;
        this.active = active;
        this.registry = registry;
    }

    @Override
    public String name() {
        return "load_skill";
    }

    @Override
    public String description() {
        return "Activate a skill by name and pin its full SOP into the active skills context.";
    }

    @Override
    public Map<String, Object> schema() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("name", Map.of("type", "string", "description", "Skill name to activate"));
        return ToolSupport.objectSchema(props, "name");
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
        return execute(args, registry);
    }

    public ToolExecutionResult execute(Map<String, Object> args, ToolRegistry targetRegistry) {
        String name = args == null ? "" : String.valueOf(args.getOrDefault("name", "")).strip();
        if (name.isBlank()) {
            return ToolExecutionResult.error("skill name is required");
        }
        Skill skill = catalog.get(name).orElse(null);
        if (skill == null) {
            return ToolExecutionResult.error("unknown skill: " + name);
        }
        try {
            SkillParser.FrontmatterResult parsed = SkillParser.parseFrontmatterAndBody(
                    Files.readString(skill.sourceDir().resolve("SKILL.md")));
            skill.updatePromptBody(parsed.body());
        } catch (Exception e) {
            System.err.println("skill " + name + " reload failed, using cached body: " + e.getMessage());
        }
        active.activate(skill.meta().name(), skill.promptBody());
        int registered = 0;
        ToolRegistry destination = targetRegistry == null ? registry : targetRegistry;
        for (ToolSpec spec : skill.toolSpecs()) {
            destination.registerSkillTool(SkillTool.fromSpec(
                    spec.name(), spec.description(), spec.inputSchemaJson(), spec.command(), spec.baseDir()));
            registered++;
        }
        return ToolExecutionResult.ok("Skill " + name + " activated. SOP pinned to env context. "
                + registered + " specialized tools registered.");
    }

    public Optional<Skill> skill(String name) {
        return catalog.get(name);
    }
}
