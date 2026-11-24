package com.study.team;

import com.study.task.Manager;
import com.study.team.registry.AgentNameRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeamManagerTest {
    @TempDir
    Path temp;

    @Test void taskCreationAndAppendAreAtomicAndSessionBound() throws Exception {
        try (var tasks = new Manager(); var manager = new TeamManager(temp.resolve("home"), temp.resolve("project"),
                null, tasks, new AgentNameRegistry())) {
            var input = new TeamRequests.TaskInput("implement", "description", java.util.List.of("tests pass"), "Alice");
            var created = manager.createTasks("session_a", "agent_a", "goal", java.util.List.of(input));
            assertTrue(created.createdTeam());
            assertEquals(1, created.tasks().getFirst().attempt());
            assertEquals(com.study.team.tasks.ReviewStatus.PENDING, created.tasks().getFirst().reviewStatus());
            org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class, () -> manager.createTasks(
                    "session_a", "agent_a", null, java.util.List.of(new TeamRequests.TaskInput("conflict", "d",
                            java.util.List.of("ok"), "alice"))));
            assertEquals(1, manager.repository().read(created.teamId()).tasks().size());
            var appended = manager.createTasks("session_a", "agent_a", null, java.util.List.of(
                    new TeamRequests.TaskInput("second", "d", java.util.List.of("ok"), "Bob")));
            org.junit.jupiter.api.Assertions.assertFalse(appended.createdTeam());
            assertEquals(created.teamId(), appended.teamId());
            assertEquals(2, manager.repository().read(created.teamId()).tasks().size());
            assertTrue(Files.exists(temp.resolve("project/.code-agent/teams").resolve(created.teamId()).resolve("team.json")));
        }
    }

    @Test void reloadsOnlyProjectTeamsAfterOwnerRelease() throws Exception {
        String name;
        try (var tasks = new Manager(); var manager = new TeamManager(temp.resolve("home"), temp.resolve("workspace"), null, tasks, null)) {
            name = manager.createTasks("session_a", "agent_a", "goal", java.util.List.of(
                    new TeamRequests.TaskInput("work", "d", java.util.List.of("ok"), "alice"))).teamName();
            assertEquals(1, manager.list().size());
        }
        try (var tasks = new Manager(); var manager = new TeamManager(temp.resolve("home"), temp.resolve("workspace"), null, tasks, null)) {
            assertTrue(manager.get(name).isPresent());
            assertTrue(manager.repository().bindingForSession("other_session").isEmpty());
        }
    }
}
