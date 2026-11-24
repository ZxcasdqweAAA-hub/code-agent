package com.study.tool;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ReadFileToolTest {
    @TempDir Path temp;
    @Test void returnsAllLargeContentAndActualRequestedSlice() throws Exception {
        Path file = temp.resolve("中文.txt");
        StringBuilder source = new StringBuilder();
        for (int i=1; i<=4100; i++) source.append("行_").append(i).append("中".repeat(24)).append('\n');
        Files.writeString(file, source);
        ReadFileTool tool = new ReadFileTool();
        var full = tool.execute(Map.of("path", file.toString()));
        assertFalse(full.error(), full.content());
        assertFalse(full.content().contains("行_4100"));
        assertFalse(full.content().contains("[truncated]"));
        assertEquals(2000, ((Number) ToolOutput.metadata(full.content()).orElseThrow().get("returned")).intValue());
        assertEquals("max_lines", ToolOutput.metadata(full.content()).orElseThrow().get("limit_reason"));
        List<String> all = new ArrayList<>();
        long next = 0;
        do {
            var page = tool.execute(Map.of("path", file.toString(), "offset", next));
            ToolOutput.body(page.content()).lines().filter(s -> s.matches("\\s*\\d+\\t.*"))
                    .map(s -> s.substring(s.indexOf('\t') + 1)).forEach(all::add);
            var meta = ToolOutput.metadata(page.content()).orElseThrow();
            if (!Boolean.TRUE.equals(meta.get("has_more"))) break;
            next = ((Number) meta.get("next_offset")).longValue();
        } while (true);
        assertEquals(source.toString().lines().toList(), all);
        var later = tool.execute(Map.of("path", file.toString(), "offset", 3000, "limit", 100));
        assertTrue(ToolOutput.body(later.content()).startsWith("  3001\t行_3001"));
        assertEquals(3100, ((Number) ToolOutput.metadata(later.content()).orElseThrow().get("end_line")).intValue());
        var largeLimit = tool.execute(Map.of("path", file.toString(), "limit", 3000));
        assertFalse(largeLimit.error());
        assertEquals(2000, ((Number) ToolOutput.metadata(largeLimit.content()).orElseThrow().get("returned")).intValue());
        var part = tool.execute(Map.of("path", file.toString(), "offset", 2742, "limit", 75));
        assertFalse(part.error(), part.content());
        assertTrue(ToolOutput.body(part.content()).startsWith("  2743\t行_2743"));
        assertEquals(75, ToolOutput.body(part.content()).lines().filter(s -> s.matches("\\s*\\d+\\t.*")).count());
        assertFalse(ToolOutput.body(part.content()).contains("行_4100"));
        var metadata = ToolOutput.metadata(part.content()).orElseThrow();
        assertEquals(2817L, ((Number) metadata.get("next_offset")).longValue());
        var tail = tool.execute(Map.of("path", file.toString(), "offset", 2817));
        assertTrue(ToolOutput.body(tail.content()).contains("行_4100"));
        assertEquals(false, ToolOutput.metadata(tail.content()).orElseThrow().get("has_more"));
    }

    @Test void handlesLineEndingsEmptyFilesAndEofWithoutPhantomLines() throws Exception {
        for (String newline : List.of("\n", "\r\n", "\r")) {
            Path file = temp.resolve("lines.txt"); Files.writeString(file, " a\t"+newline+newline+"中文"+newline);
            var result = new ReadFileTool().execute(Map.of("path", file.toString()));
            assertEquals(3, ToolOutput.body(result.content()).lines().count());
            assertTrue(ToolOutput.body(result.content()).contains("1\t a\t"));
            var eof = new ReadFileTool().execute(Map.of("path", file.toString(), "offset", Long.MAX_VALUE));
            assertFalse(eof.error());
            var metadata = ToolOutput.metadata(eof.content()).orElseThrow();
            assertNull(metadata.get("start_line")); assertNull(metadata.get("end_line")); assertNull(metadata.get("next_offset"));
            assertEquals("", ToolOutput.body(eof.content()));
        }
        Path empty = Files.createFile(temp.resolve("empty.txt"));
        var result = new ReadFileTool().execute(Map.of("path", empty.toString()));
        assertEquals(0, ((Number)ToolOutput.metadata(result.content()).orElseThrow().get("returned")).intValue());
    }

    @Test void rejectsUnsupportedOrInvalidParameters() throws Exception {
        Path file = Files.writeString(temp.resolve("x"), "x");
        for (Map<String,Object> extra : List.<Map<String,Object>>of(Map.of("offset", "1"), Map.of("offset", -1), Map.of("limit", 0), Map.of("unknown", 1))) {
            Map<String,Object> args = new HashMap<>(extra); args.put("path", file.toString());
            assertTrue(new ReadFileTool().execute(args).error());
        }
        assertFalse(new ReadFileTool().execute(Map.of("path", file.toString(), "limit", Long.MAX_VALUE)).error());
    }

    @Test void detectsModificationDuringReadAndClosesReader() throws Exception {
        Path file = Files.writeString(temp.resolve("changing.txt"), "old");
        ReadFileTool tool = new ReadFileTool() {
            int calls;
            @Override BasicFileAttributes attributes(Path path) throws IOException {
                if (++calls == 2) Files.writeString(path, "changed and longer");
                return super.attributes(path);
            }
        };
        assertTrue(tool.execute(Map.of("path", file.toString())).error());
        Files.move(file, temp.resolve("moved.txt"));
        Files.delete(temp.resolve("moved.txt"));
    }
}
