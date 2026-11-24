package com.study.session;

import com.study.conversation.Message;
import com.study.conversation.ConversationTruncation;
import com.study.llm.ToolCall;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionTest {
    @Test
    void deliveryReceiptsSurviveSnapshotsAndTruncation() throws Exception {
        var delivery = new BackgroundDelivery("task-1", "end-1", Message.user("report"));
        var state = new com.study.task.BackgroundAgentState("COMPLETED", "report", "", "end-1", 1);
        try (var writer = SessionWriter.create(tempDir, "test")) {
            writer.appendDelivery(delivery);
            writer.appendTaskState(state);
            assertEquals(List.of(delivery.report()), SessionLoader.load(tempDir));
            writer.replace(List.of(Message.user("summary")));
            writer.truncate(new ConversationTruncation("cut", 1, 0));
            writer.appendDelivery(delivery);
            var recovery = SessionLoader.inspectForResume(tempDir);
            assertTrue(recovery.deliveredTaskIds().contains(delivery.key()));
            assertTrue(recovery.messages().isEmpty());
            assertEquals(state, recovery.taskState());
        }
    }

    @Test
    void eventFieldsRoundTripAndOldRecordsRemainReadable() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        Entry old = json.readValue("{\"role\":\"user\",\"content\":\"hello\",\"ts\":1}", Entry.class);
        assertEquals("hello", old.content());
        var state = new com.study.task.BackgroundAgentState("COMPLETED", "report", "", "end-1", 1);
        var delivery = new BackgroundDelivery("task-1", "end-1", Message.user("report"));
        Entry event = new Entry("background_delivery", null, null, null, null, 1, null,
                null, null, null, null, state, delivery);
        assertEquals(event, json.readValue(json.writeValueAsString(event), Entry.class));
    }

    @TempDir
    Path tempDir;

    @Test
    void writesAndLoadsJsonlMessages() throws Exception {
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.append(Message.user("hello"));
            writer.append(Message.assistant("hi"));
        }

        List<Message> loaded = SessionLoader.load(tempDir);

        assertEquals(2, loaded.size());
        assertEquals("user", loaded.get(0).role());
        assertEquals("hello", loaded.get(0).content());
        assertEquals("assistant", loaded.get(1).role());
    }

    @Test
    void loadsOnlyLatestCommittedSnapshot() throws Exception {
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.append(Message.user("old"));
            writer.replace(List.of(Message.user("summary"), Message.assistant("ok")));
        }

        List<Message> loaded = SessionLoader.load(tempDir);

        assertEquals(2, loaded.size());
        assertEquals("summary", loaded.get(0).content());
        assertEquals("ok", loaded.get(1).content());
    }

    @Test
    void snapshotCommitIsWrittenAfterEveryMessageInItsGeneration() throws Exception {
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.replace(List.of(Message.user("summary"), Message.assistant("answer")));
        }

        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        List<Entry> entries = Files.readAllLines(tempDir.resolve("conversation.jsonl")).stream()
                .map(line -> {
                    try {
                        return json.readValue(line, Entry.class);
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }).toList();

        assertEquals(List.of("snapshot", "snapshot", "snapshot_commit"),
                entries.stream().map(Entry::type).toList());
        assertEquals(entries.getFirst().snapshotId(), entries.getLast().snapshotId());
        assertEquals(entries.get(1).snapshotId(), entries.getLast().snapshotId());
    }

    @Test
    void ignoresUncommittedSnapshot() throws Exception {
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.append(Message.user("stable"));
        }
        String partial = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                new Entry("snapshot", "user", "partial", null, null, 1, null, "unfinished"));
        Files.writeString(tempDir.resolve("conversation.jsonl"), partial + System.lineSeparator(),
                StandardOpenOption.APPEND);

        List<Message> loaded = SessionLoader.load(tempDir);

        assertEquals(List.of(Message.user("stable")), loaded);
    }

    @Test
    void stillLoadsLegacyCompactMarker() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        String log = json.writeValueAsString(new Entry(null, "user", "old", null, null, 1, "model"))
                + System.lineSeparator()
                + json.writeValueAsString(new Entry("compact", null, null, null, null, 2, null))
                + System.lineSeparator()
                + json.writeValueAsString(new Entry(null, "user", "legacy summary", null, null, 3, null))
                + System.lineSeparator();
        Files.writeString(tempDir.resolve("conversation.jsonl"), log);

        assertEquals(List.of(Message.user("legacy summary")), SessionLoader.load(tempDir));
    }

    @Test
    void badJsonLineDoesNotPreventLaterValidMessagesFromLoading() throws Exception {
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.append(Message.user("before"));
        }
        Files.writeString(tempDir.resolve("conversation.jsonl"), "{broken-json" + System.lineSeparator(),
                StandardOpenOption.APPEND);
        try (SessionWriter writer = SessionWriter.open(tempDir, "deepseek-chat")) {
            writer.append(Message.assistant("after"));
        }

        assertEquals(List.of(Message.user("before"), Message.assistant("after")), SessionLoader.load(tempDir));
    }

    @Test
    void persistedRollbackSnapshotSurvivesReload() throws Exception {
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.append(Message.assistant("stable"));
            writer.append(Message.user("failed turn"));
            writer.replace(List.of(Message.assistant("stable")));
        }

        assertEquals(List.of(Message.assistant("stable")), SessionLoader.load(tempDir));
    }

    @Test
    void persistedTruncationRemovesOnlyTailWithoutSnapshot() throws Exception {
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.append(Message.assistant("stable"));
            writer.append(Message.user("failed turn"));
            writer.append(Message.assistant("partial"));
            writer.truncate(new ConversationTruncation("rollback-1", 3, 1));
        }

        assertEquals(List.of(Message.assistant("stable")), SessionLoader.load(tempDir));
        String log = Files.readString(tempDir.resolve("conversation.jsonl"));
        assertTrue(log.contains("\"type\":\"truncate\""));
        assertFalse(log.contains("\"type\":\"snapshot\""));
    }

    @Test
    void duplicateTruncationOperationIsAppliedOnlyOnce() throws Exception {
        ConversationTruncation operation = new ConversationTruncation("rollback-once", 3, 1);
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.append(Message.user("stable"));
            writer.append(Message.user("failed-1"));
            writer.append(Message.assistant("failed-2"));
            writer.truncate(operation);
            writer.append(Message.user("later-1"));
            writer.append(Message.assistant("later-2"));
            writer.truncate(operation);
        }

        assertEquals(List.of(
                Message.user("stable"), Message.user("later-1"), Message.assistant("later-2")),
                SessionLoader.load(tempDir));
    }

    @Test
    void invalidTruncationRangeIsIgnoredDuringLoad() throws Exception {
        try (SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat")) {
            writer.append(Message.user("stable"));
            writer.truncate(new ConversationTruncation("wrong-size", 5, 0));
        }

        assertEquals(List.of(Message.user("stable")), SessionLoader.load(tempDir));
    }

    @Test
    void writerRejectsWritesAfterFailure() throws Exception {
        SessionWriter writer = SessionWriter.create(tempDir, "deepseek-chat");
        writer.close();

        assertThrows(java.io.IOException.class, () -> writer.append(Message.user("first")));
        assertThrows(java.io.IOException.class, () -> writer.append(Message.user("second")));
    }

    @Test
    void truncatesOrphanedAssistantToolCalls() {
        List<Message> loaded = SessionLoader.truncateOrphanedToolCalls(List.of(
                Message.user("read"),
                Message.assistantWithToolCalls("", List.of(new ToolCall("1", "ReadFile", "{}")))));

        assertEquals(3, loaded.size());
        assertEquals("user", loaded.get(0).role());
        assertEquals("1", loaded.getLast().toolResults().getFirst().toolCallId());
        assertTrue(loaded.getLast().toolResults().getFirst().content().contains("可能尚未执行"));
    }

    @Test
    void listsOnlyNewFormatSessionDirectories() throws Exception {
        Path sessions = tempDir.resolve("sessions");
        Path valid = sessions.resolve("20260709-120000-abcd");
        Path old = sessions.resolve("1717000000-abc12345");
        Files.createDirectories(valid);
        Files.createDirectories(old);
        try (SessionWriter writer = SessionWriter.create(valid, "deepseek-chat")) {
            writer.append(Message.user("first message"));
        }

        List<SessionInfo> infos = SessionList.list(sessions);

        assertEquals(1, infos.size());
        assertEquals("20260709-120000-abcd", infos.get(0).id());
        assertTrue(infos.get(0).title().contains("first message"));
        assertFalse(Files.exists(old.resolve("conversation.jsonl")));
    }

    @Test
    void sessionWriterUsesFileLock() throws Exception {
        try (SessionWriter ignored = SessionWriter.create(tempDir, "deepseek-chat")) {
            assertThrows(java.nio.channels.OverlappingFileLockException.class,
                    () -> SessionWriter.open(tempDir, "deepseek-chat"));
        }
    }

    @Test
    void cleanerRemovesExpiredSessionIncludingToolResults() throws Exception {
        Path sessions = tempDir.resolve("sessions");
        Path expired = sessions.resolve("20200101-000000-abcd");
        Files.createDirectories(expired.resolve("tool-results"));
        Files.writeString(expired.resolve("tool-results/result"), "large result");

        SessionCleaner.cleanExpired(sessions, Duration.ofDays(1));

        assertFalse(Files.exists(expired));
    }
}
