package com.study.tool;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ToolContextTest {
    @Test void runtimeIdentitySurvivesCwdAndTeamContextChanges() {
        var identity = new com.study.agent.AgentInvocation("session_a", "agent_a", false,
                Path.of("project"), com.study.permission.Mode.PLAN);
        var context = ToolContext.root().withInvocation(identity).withCwdInstance(Path.of("worktree")).withTeam(null);
        assertEquals(identity, context.invocation().orElseThrow());
        assertEquals(com.study.permission.Mode.PLAN, context.invocation().orElseThrow().mode());
        assertEquals(Path.of("project").toAbsolutePath().normalize(), context.invocation().orElseThrow().projectRoot());
    }
    @Test
    void resolvesRelativePathsAgainstCwd() {
        Path cwd = Path.of("build", "wt").toAbsolutePath().normalize();
        ToolContext context = ToolContext.withCwd(cwd);

        assertEquals(cwd.resolve("src/Main.java").normalize(), context.resolvePath("src/Main.java"));
    }

    @Test
    void absolutePathStaysAbsolute() {
        Path absolute = Path.of("").toAbsolutePath().normalize();

        assertEquals(absolute, ToolContext.withCwd(Path.of("other")).resolvePath(absolute.toString()));
    }
}
