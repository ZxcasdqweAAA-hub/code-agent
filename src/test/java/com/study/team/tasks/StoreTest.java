package com.study.team.tasks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class StoreTest {
    @TempDir
    Path temp;

    @Test
    void createsTasksAndTracksBlockers() throws Exception {
        Store store = new Store(temp.resolve("tasks.json"));
        Task first = store.create("first", "", "alice", List.of());
        Task second = store.create("second", "", "bob", List.of(first.id()));

        assertFalse(store.get(second.id()).orElseThrow().isReady());

        store.update(first.id(), "", null, null, "completed", List.of(), List.of());
        assertEquals(Status.COMPLETED, store.get(first.id()).orElseThrow().task().status());
    }
}
