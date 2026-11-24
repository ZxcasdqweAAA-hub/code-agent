package com.study.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class GrepToolTest {
    @TempDir Path temp;
    @Test void eachMatchHasIndependentContextAndDoesNotConsumeLimit() throws Exception {
        Path file = Files.writeString(temp.resolve("context.txt"), "first\nneedle1\nneedle2\ntail\nneedle3\n");
        var tool = new GrepTool();
        var result = tool.execute(Map.of("path", file.toString(), "pattern", "needle", "before", 1, "after", 1, "limit", 2));
        assertFalse(result.error(), result.content());
        String expected = file + ":1:first\n" + file + ":2:needle1\n" + file + ":3:needle2\n"
                + file + ":2:needle1\n" + file + ":3:needle2\n" + file + ":4:tail";
        assertTrue(ToolOutput.body(result.content()).startsWith(expected), result.content());
        assertEquals(2, ToolOutput.metadata(result.content()).orElseThrow().get("returned"));
        assertEquals(true, ToolOutput.metadata(result.content()).orElseThrow().get("has_more"));
        var boundary = tool.execute(Map.of("path", file.toString(), "pattern", "first|needle3", "before", 10, "after", 10));
        assertEquals(10, ToolOutput.body(boundary.content()).lines().count());
        assertEquals(false, ToolOutput.metadata(boundary.content()).orElseThrow().get("has_more"));
        for (Object invalid : Arrays.asList(-1, 2147483648L, "1", 1.5, null)) {
            Map<String, Object> args = new HashMap<>();
            args.put("path", file.toString()); args.put("pattern", "needle"); args.put("before", invalid);
            assertTrue(tool.execute(args).error());
        }
    }
    @Test void defaultsAndCrossFilePagesPreserveLongLines() throws Exception {
        String longLine = "needle" + "中文".repeat(400);
        for (String name : List.of("a.txt", "b.txt")) {
            Files.writeString(temp.resolve(name), ("needle needle\n").repeat(75) + longLine + "\n");
        }
        var tool = new GrepTool();
        var props = (Map<?, ?>) tool.schema().get("properties");
        assertEquals(0L, ((Map<?, ?>) props.get("offset")).get("default"));
        assertEquals(100L, ((Map<?, ?>) props.get("limit")).get("default"));
        var first = tool.execute(Map.of("path", temp.toString(), "pattern", "needle"));
        assertFalse(first.error(), first.content());
        var meta = ToolOutput.metadata(first.content()).orElseThrow();
        assertEquals(100, meta.get("returned"));
        assertEquals(true, meta.get("has_more"));
        assertEquals(100, meta.get("next_offset"));
        assertTrue(first.content().contains(longLine));
        assertFalse(first.content().contains("[truncated]"));
        assertFalse(meta.containsKey("total"));
        var tail = tool.execute(Map.of("path", temp.toString(), "pattern", "needle", "offset", 100));
        assertEquals(52, ToolOutput.metadata(tail.content()).orElseThrow().get("returned"));
        assertTrue(ToolOutput.body(tail.content()).startsWith(temp.resolve("b.txt") + ":25:"));
        var all = tool.execute(Map.of("path", temp.toString(), "pattern", "needle", "limit", 152));
        assertEquals(152, ToolOutput.metadata(all.content()).orElseThrow().get("returned"));
        assertEquals(false, ToolOutput.metadata(all.content()).orElseThrow().get("has_more"));
        var empty = tool.execute(Map.of("path", temp.toString(), "pattern", "needle", "offset", Long.MAX_VALUE));
        assertEquals(0, ToolOutput.metadata(empty.content()).orElseThrow().get("returned"));
        assertNull(ToolOutput.metadata(empty.content()).orElseThrow().get("next_offset"));
    }

    @Test void filterReadFailuresAndInvalidArgumentsAreExplicit() throws Exception {
        Files.write(temp.resolve("a.txt"), new byte[]{(byte) 0xc3, 0x28});
        Files.writeString(temp.resolve("b.txt"), "needle");
        Files.writeString(temp.resolve("ignored.java"), "needle");
        var tool = new GrepTool();
        var result = tool.execute(Map.of("path", temp.toString(), "pattern", "needle", "glob", "*.txt"));
        assertFalse(result.error(), result.content());
        assertEquals(1, ToolOutput.metadata(result.content()).orElseThrow().get("returned"));
        assertEquals(false, ToolOutput.metadata(result.content()).orElseThrow().get("complete"));
        assertTrue(result.content().contains("读取失败"));
        assertFalse(result.content().contains("ignored.java"));
        for (var extra : List.of(Map.of("offset", -1), Map.of("limit", 0), Map.of("offset", "0"))) {
            Map<String, Object> args = new HashMap<>(extra);
            args.put("path", temp.toString()); args.put("pattern", "needle");
            assertTrue(tool.execute(args).error());
        }
    }
}
