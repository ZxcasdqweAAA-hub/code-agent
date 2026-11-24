package com.study.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class FilterTest {
    @Test
    void removesAgentToolByDefault() {
        List<String> out = Filter.applyAgentToolFilter(new Filter.FilterParams(
                List.of("ReadFile", "Agent", "Bash"), 1, false, List.of(), List.of()));

        assertEquals(List.of("ReadFile", "Bash"), out);
    }

    @Test
    void backgroundKeepsFileAndShellTools() {
        List<String> out = Filter.applyAgentToolFilter(new Filter.FilterParams(
                List.of("ReadFile", "WriteFile", "Agent", "mcp__ctx__resolve"), 1, true, List.of(), List.of()));

        assertEquals(List.of("ReadFile", "WriteFile", "mcp__ctx__resolve"), out);
    }

    @Test
    void appliesWhitelistAndBlacklist() {
        List<String> out = Filter.applyAgentToolFilter(new Filter.FilterParams(
                List.of("ReadFile", "Glob", "Bash"), 1, false,
                List.of("ReadFile", "Bash"), List.of("Bash")));

        assertEquals(List.of("ReadFile"), out);
        assertFalse(out.contains("Bash"));
    }
}
