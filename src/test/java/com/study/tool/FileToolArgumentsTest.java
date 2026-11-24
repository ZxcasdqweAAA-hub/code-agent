package com.study.tool;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.math.BigInteger;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class FileToolArgumentsTest {
    @Test void validatesContextIntRangeAndSchemaDefaults() {
        assertEquals(0, FileToolArguments.nonNegativeInt(Map.of(), "before", 0));
        assertEquals(Integer.MAX_VALUE, FileToolArguments.nonNegativeInt(Map.of("before", Integer.MAX_VALUE), "before", 0));
        assertThrows(IllegalArgumentException.class, () -> FileToolArguments.nonNegativeInt(Map.of("before", 2147483648L), "before", 0));
        assertEquals(100L, FileToolArguments.integerProperty("默认 100", 1, 100).get("default"));
        var page = ToolOutput.page("Grep", 100, 50, false, "requested_limit");
        assertEquals(false, page.get("has_more"));
        assertNull(page.get("next_offset"));
        assertFalse(page.containsKey("total"));
    }
    @Test void rejectsInvalidArgumentsAndPreservesLongValues() throws Exception {
        for (Object invalid : Arrays.asList(null, "3", true, 1.5, -1, new BigInteger("9223372036854775808"))) {
            Map<String, Object> args = new HashMap<>(); args.put("offset", invalid);
            assertThrows(IllegalArgumentException.class, () -> FileToolArguments.nonNegativeLong(args, "offset", 0));
        }
        assertEquals(Long.MAX_VALUE, FileToolArguments.nonNegativeLong(Map.of("offset", Long.MAX_VALUE), "offset", 0));
        assertEquals(0, FileToolArguments.nonNegativeLong(Map.of(), "offset", 0));
        assertTrue(FileToolArguments.positiveLong(Map.of(), "limit").isEmpty());
        assertThrows(IllegalArgumentException.class, () -> FileToolArguments.positiveLong(Map.of("limit", 0), "limit"));
        assertThrows(IllegalArgumentException.class, () -> FileToolArguments.validateKeys(Map.of("unknown", 1), Set.of("path")));
        assertThrows(IllegalArgumentException.class, () -> FileToolArguments.requiredString(Map.of("path", 3), "path"));
        Map<String, Object> json = new ObjectMapper().readValue("{\"offset\":2742,\"limit\":9223372036854775807}", new TypeReference<>() {});
        assertEquals(2742, FileToolArguments.nonNegativeLong(json, "offset", 0));
        assertEquals(Long.MAX_VALUE, FileToolArguments.positiveLong(json, "limit").orElseThrow());
    }

    @Test void outputHeaderPreservesBodyAndIgnoresUntrustedBodyHeaders() {
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("tool", "ReadFile"); header.put("next_offset", null); header.put("offset", Long.MAX_VALUE);
        String body = "  中文\t\r\n[tool-output] {\"tool\":\"fake\"}\n";
        String output = ToolOutput.format(header, body);
        assertEquals(header, ToolOutput.metadata(output).orElseThrow());
        assertEquals(body, ToolOutput.body(output));
        assertEquals(body, ToolOutput.body(output.replaceFirst("\n\n", "\r\n\r\n")));
        assertTrue(ToolOutput.metadata("ordinary\n" + output).isEmpty());
        assertEquals("[tool-output] invalid\n\nbody", ToolOutput.body("[tool-output] invalid\n\nbody"));
        assertEquals("old plain output", ToolOutput.body("old plain output"));
    }
}
