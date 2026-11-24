package com.study.tool;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToolRegistryDeferredTest {
    @Test
    void deferredToolIsLoadedByToolSearch() {
        ToolRegistry registry = new ToolRegistry();
        registry.register(new ToolSearchTool(registry));
        registry.register(new DeferredExampleTool());

        assertFalse(schemaNames(registry).contains("DeferredExample"));
        assertTrue(registry.getDeferredToolNames().contains("DeferredExample"));
        assertTrue(registry.deferredToolsReminder().contains("select:<name>"));

        ToolExecutionResult result = registry.execute("ToolSearch", "{\"query\":\"select:DeferredExample\"}");

        assertFalse(result.error());
        assertTrue(result.content().contains("DeferredExample"));
        assertTrue(schemaNames(registry).contains("DeferredExample"));
        assertFalse(registry.getDeferredToolNames().contains("DeferredExample"));
    }

    private String schemaNames(ToolRegistry registry) {
        return registry.getAllSchemas("openai").stream()
                .map(schema -> String.valueOf(schema.get("name")))
                .reduce("", (left, right) -> left + "," + right);
    }

    private static final class DeferredExampleTool implements Tool {
        @Override
        public String name() {
            return "DeferredExample";
        }

        @Override
        public String description() {
            return "Example deferred tool";
        }

        @Override
        public Map<String, Object> schema() {
            return Map.of("type", "object");
        }

        @Override
        public boolean readOnly() {
            return true;
        }

        @Override
        public boolean shouldDefer() {
            return true;
        }

        @Override
        public ToolExecutionResult execute(Map<String, Object> args) {
            return ToolExecutionResult.ok("ok");
        }
    }
}
