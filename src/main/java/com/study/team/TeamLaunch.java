package com.study.team;
import com.study.subagent.Definition;
/** Persisted role snapshot; recovery does not silently adopt a changed role prompt. */
public record TeamLaunch(int schemaVersion, Definition definition, String systemPrompt) {
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("fork")
    private static abstract class DefinitionView {}
    public static TeamLaunch read(java.nio.file.Path path) throws java.io.IOException {
        return new com.fasterxml.jackson.databind.ObjectMapper().addMixIn(Definition.class, DefinitionView.class)
                .readValue(path.toFile(), TeamLaunch.class);
    }
}
