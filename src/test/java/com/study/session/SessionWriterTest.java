package com.study.session;

import com.study.conversation.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class SessionWriterTest {
    @Test
    void preservesReasoningAcrossAppendAndSnapshot() throws Exception {
        var call = new com.study.llm.ToolCall("call", "ReadFile", "{}");
        var messages = java.util.List.of(Message.user("task"),
                Message.assistantWithToolCalls("checking", java.util.List.of(call), " think\nfirst "),
                Message.toolResults(java.util.List.of(new com.study.llm.ToolResult("call", "ok", false))),
                Message.assistant("done", "final reasoning"), Message.assistant("empty", ""));
        try (var writer = SessionWriter.create(tempDir, "test")) {
            for (var message : messages) writer.append(message);
            assertEquals(messages, SessionLoader.load(tempDir));
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            var entry = json.readTree(Files.readAllLines(writer.file()).get(1));
            assertEquals(" think\nfirst ", entry.path("reasoning_content").asText());
            assertEquals("call", entry.path("tool_calls").get(0).path("id").asText());
            writer.replace(messages);
        }
        assertEquals(messages, SessionLoader.loadForResume(tempDir));
    }

    @Test
    void nestedMessageJsonKeepsReasoningPresenceAndWireName() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (String reasoning : java.util.Arrays.asList(null, "", " keep\nthis ")) {
            var message = Message.assistant("ok", reasoning);
            var tree = json.readTree(json.writeValueAsString(java.util.Map.of("report", message)));
            var report = tree.path("report");
            assertEquals(reasoning != null, report.has("reasoning_content"));
            org.junit.jupiter.api.Assertions.assertFalse(report.has("reasoningContent"));
            assertEquals(message, json.treeToValue(report, Message.class));
        }
    }

    @Test
    void separatesDamagedAndUnterminatedTailsBeforeAppend() throws Exception {
        for (String tail : java.util.List.of("{broken", "{\"role\":\"user\",\"content\":\"old\",\"ts\":1}")) {
            Path dir = java.nio.file.Files.createTempDirectory(tempDir, "tail");
            java.nio.file.Files.writeString(dir.resolve("conversation.jsonl"), tail);
            try (var writer = SessionWriter.openForResume(dir, "test")) {
                writer.append(Message.assistant("after"));
            }
            assertEquals(Message.assistant("after"), SessionLoader.load(dir).getLast());
        }
    }

    @TempDir
    Path tempDir;

    @Test
    void resumeWriterFailsFastWhenLockedAndCanOpenAfterRelease() throws Exception {
        Path session = tempDir.resolve("20260827-120000-abcd");
        Files.createDirectories(session);
        try (SessionWriter owner = SessionWriter.create(session, "model")) {
            owner.append(Message.user("first"));
            assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
                    assertThrows(IOException.class, () -> SessionWriter.openForResume(session, "model")));
        }

        try (SessionWriter resumed = SessionWriter.openForResume(session, "model")) {
            resumed.append(Message.assistant("second"));
        }

        assertEquals(2, SessionLoader.loadForResume(session).size());
    }

    @Test
    void resumeWriterRejectsMissingDirectory() {
        assertThrows(IOException.class,
                () -> SessionWriter.openForResume(tempDir.resolve("missing"), "model"));
    }
}
