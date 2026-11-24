package com.study.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class GlobToolTest {
    @TempDir Path temp;

    @Test void defaultsAndPaginationReturnSortedFiles() throws Exception {
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 150; i++) expected.add(Files.writeString(temp.resolve("%03d.txt".formatted(i)), "x").toString());
        GlobTool tool = new GlobTool();
        var props = (Map<?, ?>) tool.schema().get("properties");
        assertEquals(0L, ((Map<?, ?>) props.get("offset")).get("default"));
        assertEquals(100L, ((Map<?, ?>) props.get("limit")).get("default"));
        var first = tool.execute(Map.of("path", temp.toString(), "pattern", "*.txt"));
        assertFalse(first.error(), first.content());
        var meta = ToolOutput.metadata(first.content()).orElseThrow();
        assertEquals(100, meta.get("returned"));
        assertEquals(true, meta.get("has_more"));
        assertEquals(100, meta.get("next_offset"));
        assertEquals(expected.subList(0, 100), ToolOutput.body(first.content()).lines().limit(100).toList());
        assertTrue(first.content().contains("默认 limit=100"));
        var tail = tool.execute(Map.of("path", temp.toString(), "pattern", "*.txt", "offset", 100));
        assertEquals(expected.subList(100, 150), ToolOutput.body(tail.content()).lines().toList());
        for (long limit : List.of(150L, Long.MAX_VALUE)) {
            var all = tool.execute(Map.of("path", temp.toString(), "pattern", "*.txt", "limit", limit));
            assertEquals(expected, ToolOutput.body(all.content()).lines().toList());
            assertEquals(false, ToolOutput.metadata(all.content()).orElseThrow().get("has_more"));
        }
        var empty = tool.execute(Map.of("path", temp.toString(), "pattern", "*.txt", "offset", Long.MAX_VALUE));
        assertNull(ToolOutput.metadata(empty.content()).orElseThrow().get("next_offset"));
        assertEquals(0, ToolOutput.metadata(empty.content()).orElseThrow().get("returned"));
        assertFalse(first.content().contains("[truncated]"));
        try (var paths = Files.list(temp)) {
            for (Path p : paths.toList()) Files.delete(p);
        }
    }

    @Test void invalidArgumentsAndTraversalErrorsAreExplicit() {
        var tool = new GlobTool();
        for (var extra : List.of(Map.of("limit", 0), Map.of("offset", -1), Map.of("limit", "100"))) {
            Map<String, Object> args = new HashMap<>(extra);
            args.put("pattern", "*"); args.put("path", temp.toString());
            assertTrue(tool.execute(args).error());
        }
        assertTrue(tool.execute(Map.of("pattern", "*", "path", temp.resolve("missing").toString())).error());
    }
}
