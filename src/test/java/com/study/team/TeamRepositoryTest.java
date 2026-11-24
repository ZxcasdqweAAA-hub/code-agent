package com.study.team;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
class TeamRepositoryTest {
    @TempDir Path project;
    static TeamSnapshot initial(Path project) {
        return new TeamSnapshot(new TeamState(1, "team_a", "team-a", "goal", "agent_lead", "session_a",
                project.toString(), TeamStatus.OPEN, 0, 1, 0, "", java.util.List.of()), Map.of(), Map.of(), Map.of());
    }
    @Test void committedEventsReplayAndIncompleteTailIsBackedUp() throws Exception {
        Path log;
        try (var repository = new TeamRepository(project)) {
            repository.create(initial(project));
            repository.transact("team_a", before -> new TeamMutation.Change<>(before, "ok"));
            log = repository.teamDir("team_a").resolve("events.jsonl");
        }
        Files.writeString(log, "{unfinished", StandardOpenOption.APPEND);
        try (var repository = new TeamRepository(project)) {
            assertEquals(2, repository.read("team_a").team().revision());
            assertTrue(repository.warnings().stream().anyMatch(w -> w.contains("incomplete")));
            assertTrue(Files.readString(log).endsWith("\n"));
        }
    }
    @Test void completeCorruptRecordIsNotSkippedAndOwnerIsReleased() throws Exception {
        Path log;
        try (var repository = new TeamRepository(project)) {
            repository.create(initial(project));
            log = repository.teamDir("team_a").resolve("events.jsonl");
        }
        Files.writeString(log, "bad record\n", StandardOpenOption.APPEND);
        assertThrows(IOException.class, () -> new TeamRepository(project));
        // The failure must not leak the owner lock.
        assertThrows(IOException.class, () -> new TeamRepository(project));
        assertTrue(Files.readString(log).contains("bad record"));
    }
    @Test void projectionFailureDoesNotTurnACommittedChangeIntoFailure() throws Exception {
        try (var repository = new TeamRepository(project, boundary -> {
            if (boundary.equals("projection")) throw new IOException("projection unavailable");
        })) {
            assertEquals(1, repository.create(initial(project)).team().revision());
            assertFalse(repository.warnings().isEmpty());
            assertFalse(Files.exists(repository.teamDir("team_a").resolve("team.json")));
        }
        try (var repository = new TeamRepository(project)) {
            assertEquals(1, repository.read("team_a").team().revision());
            assertTrue(Files.exists(repository.teamDir("team_a").resolve("team.json")));
        }
    }
    @Test void ownerCannotBeStolenAndCanBeReacquiredAfterClose() throws Exception {
        try (var first = new TeamRepository(project)) {
            assertThrows(IOException.class, () -> new TeamRepository(project));
            assertEquals(project.resolve(".code-agent/teams/team_a/agents/agent_a"), first.memberDir("team_a", "agent_a"));
        }
        try (var second = new TeamRepository(project)) { assertTrue(Files.isDirectory(second.root())); }
    }
    @Test void invalidIdsAreRejectedAndAtomicWritesReplaceACompleteDocument() throws Exception {
        try (var repository = new TeamRepository(project)) {
            assertThrows(IOException.class, () -> repository.teamDir("../outside"));
            var file = repository.teamDir("team_a").resolve("team.json");
            Persistence.writeJson(file, Map.of("revision", 1));
            Persistence.writeJson(file, Map.of("revision", 2));
            assertEquals(2, Persistence.readJson(file, Map.class, Map.of()).get("revision"));
            try (var files = Files.list(file.getParent())) { assertEquals(1, files.count()); }
        }
    }
}
