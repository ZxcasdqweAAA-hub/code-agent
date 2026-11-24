package com.study.session;

import com.study.conversation.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SessionLoaderTest {
    @Test
    void distinguishesMissingNullAndEmptyReasoningInOldLogs() throws Exception {
        Files.writeString(tempDir.resolve("conversation.jsonl"), """
                {"role":"assistant","content":"old","ts":1}
                {"role":"assistant","content":"null","reasoning_content":null,"ts":2}
                {"role":"assistant","content":"empty","reasoning_content":"","ts":3}
                {"role":"assistant","content":"text","reasoning_content":" keep\\nthis ","ts":4}
                """);
        var loaded = SessionLoader.loadForResume(tempDir);
        assertEquals(4, loaded.size());
        org.junit.jupiter.api.Assertions.assertNull(loaded.get(0).reasoningContent());
        org.junit.jupiter.api.Assertions.assertNull(loaded.get(1).reasoningContent());
        assertEquals("", loaded.get(2).reasoningContent());
        assertEquals(" keep\nthis ", loaded.get(3).reasoningContent());
    }

    @Test
    void repairsOnlyMissingTailResultsAndPersistsIdempotently() throws Exception {
        var first = new com.study.llm.ToolCall("a", "ReadFile", "{}");
        var second = new com.study.llm.ToolCall("b", "ReadFile", "{}");
        var real = new com.study.llm.ToolResult("a", "real", false);
        try (var writer = SessionWriter.create(tempDir, "test")) {
            writer.append(Message.user("task"));
            writer.append(Message.assistantWithToolCalls("keep text", List.of(first, second)));
            writer.append(Message.toolResults(List.of(real)));
            var recovery = SessionLoader.inspectForResume(tempDir);
            assertEquals(1, recovery.repairs().size());
            assertEquals("b", recovery.repairs().getFirst().toolResults().getFirst().toolCallId());
            assertEquals("keep text", recovery.messages().get(1).content());
            assertEquals(real, recovery.messages().get(2).toolResults().getFirst());
            for (var repair : recovery.repairs()) writer.append(repair);
            assertEquals(List.of(), SessionLoader.inspectForResume(tempDir).repairs());
            assertEquals(recovery.messages(), SessionLoader.load(tempDir));
        }
    }

    @TempDir
    Path tempDir;

    @Test
    void strictLoadAcceptsValidRecordsAndDamagedTail() throws Exception {
        Files.writeString(tempDir.resolve("conversation.jsonl"), """
                {"role":"user","content":"hello","ts":1,"model":"test"}
                {"role":"assistant","content":"world","ts":2}
                {broken-tail
                """);

        assertEquals(List.of(Message.user("hello"), Message.assistant("world")),
                SessionLoader.loadForResume(tempDir));
    }

    @Test
    void strictLoadRejectsMissingEmptyAndCompletelyInvalidFiles() throws Exception {
        Path missing = tempDir.resolve("missing");
        Files.createDirectories(missing);
        assertThrows(IOException.class, () -> SessionLoader.loadForResume(missing));

        Path empty = tempDir.resolve("empty");
        Files.createDirectories(empty);
        Files.writeString(empty.resolve("conversation.jsonl"), "");
        assertThrows(IOException.class, () -> SessionLoader.loadForResume(empty));

        Path invalid = tempDir.resolve("invalid");
        Files.createDirectories(invalid);
        Files.writeString(invalid.resolve("conversation.jsonl"), "secret-token-not-json\n{}\n");
        IOException error = assertThrows(IOException.class, () -> SessionLoader.loadForResume(invalid));
        assertFalse(error.getMessage().contains("secret-token-not-json"));
    }

    @Test
    void strictLoadAcceptsCommittedSnapshot() throws Exception {
        Files.writeString(tempDir.resolve("conversation.jsonl"), """
                {"type":"snapshot","role":"user","content":"snapshot","ts":1,"snapshot_id":"s1"}
                {"type":"snapshot_commit","ts":2,"snapshot_id":"s1"}
                """);

        assertEquals(List.of(Message.user("snapshot")), SessionLoader.loadForResume(tempDir));
    }
}
