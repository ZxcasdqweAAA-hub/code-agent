package com.study.task;

import com.study.conversation.Message;
import com.study.permission.Mode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class BackgroundAgentStoreTest {
    @TempDir Path parent;

    @Test void readsLegacyMetadataAndRoundTripsV2Mapping() throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var old = json.valueToTree(metadata("legacy"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) old).remove("parentWorkspace");
        var decoded = json.treeToValue(old, BackgroundAgentMetadata.class);
        assertNull(decoded.parentWorkspace());
        assertEquals(1, decoded.schemaVersion());
        var store = new BackgroundAgentStore(parent);
        var mapping = mappedMetadata("v2", parent.resolve("source").toString(), 2);
        try (var saved = store.create(mapping, List.of(Message.user("task")))) {}
        var record = store.inspect(parent).getFirst();
        assertNull(record.error());
        assertEquals(mapping, record.metadata());
        try (var reopened = store.open(record)) { assertEquals("RUNNING", reopened.state().status()); }
    }

    @Test void rejectsIncompleteV2MappingAndUnknownVersionsWithoutDeletingRecords() throws Exception {
        var store = new BackgroundAgentStore(parent);
        for (String source : java.util.Arrays.asList(null, "relative", parent.resolve("target").toString())) {
            assertThrows(java.io.IOException.class, () -> store.create(mappedMetadata("invalid", source, 2), List.of(Message.user("task"))));
        }
        var dir = Files.createDirectories(parent.resolve("subagents/unknown"));
        Files.writeString(dir.resolve("metadata.json"), new com.fasterxml.jackson.databind.ObjectMapper()
                .writeValueAsString(mappedMetadata("unknown", parent.resolve("source").toString(), 99)));
        assertNotNull(store.inspect(parent).getFirst().error());
        assertTrue(Files.isRegularFile(dir.resolve("metadata.json")));
    }

    private BackgroundAgentMetadata mappedMetadata(String id, String source, int version) {
        return new BackgroundAgentMetadata(version, id, parent.getFileName().toString(), "call", "worker", "task",
                false, true, parent.resolve("target").toString(), "tree", "general-purpose", "system", List.of("WriteFile"),
                Mode.ACCEPT_EDITS, 5, false, "test", 1, source);
    }

    BackgroundAgentMetadata metadata(String id) {
        return new BackgroundAgentMetadata(1, id, parent.getFileName().toString(), "call-1", "worker", "task",
                true, true, parent.toString(), "", "fork", "system", List.of("ReadFile"),
                Mode.DEFAULT, 5, false, "test", 1);
    }

    @Test void commitsInitialConversationAndLocksLiveSession() throws Exception {
        var store = new BackgroundAgentStore(parent);
        try (var saved = store.create(metadata("task_1"), List.of(Message.user("task")))) {
            assertTrue(Files.isRegularFile(saved.record().directory().resolve("metadata.json")));
            assertEquals(List.of(Message.user("task")), saved.conversation().getMessages());
            assertThrows(java.io.IOException.class, () -> store.open(saved.record()));
            saved.saveState(new BackgroundAgentState("COMPLETED", "report", "", "end", 2));
        }
        var record = store.inspect(parent).getFirst();
        try (var reopened = store.open(record)) { assertEquals("report", reopened.state().result()); }
    }

    @Test void retainsInvalidAndUncommittedRecordsWithoutOpeningThem() throws Exception {
        var store = new BackgroundAgentStore(parent);
        Files.createDirectories(parent.resolve("subagents/partial"));
        Files.createDirectories(parent.resolve("subagents/bad"));
        Files.writeString(parent.resolve("subagents/bad/metadata.json"), "{broken");
        var records = store.inspect(parent);
        assertEquals(2, records.size());
        assertTrue(records.stream().allMatch(record -> record.error() != null));
        assertTrue(Files.exists(parent.resolve("subagents/partial")));
    }

    @Test void refusesUnrelatedDeletionAndDuplicateCreation() throws Exception {
        var store = new BackgroundAgentStore(parent);
        try (var saved = store.create(metadata("task_1"), List.of(Message.user("task")))) {
            assertThrows(java.io.IOException.class, () -> store.create(metadata("task_1"), List.of(Message.user("other"))));
        }
        Path sibling = Files.createDirectory(parent.resolve("keep"));
        Files.writeString(sibling.resolve("sentinel"), "keep");
        assertThrows(java.io.IOException.class, () -> store.deleteDelivered(
                new BackgroundAgentStore.BackgroundAgentRecord(sibling, metadata("task_1"), null)));
        assertTrue(Files.exists(sibling.resolve("sentinel")));
        store.deleteDelivered(store.inspect(parent).getFirst());
        assertFalse(Files.exists(parent.resolve("subagents/task_1")));
    }
}
