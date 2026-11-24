package com.study.agent;

import com.study.subagent.Catalog;
import org.junit.jupiter.api.Test;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class AgentToolContractTest {
    @org.junit.jupiter.api.io.TempDir Path project;
    @Test void teamSpawnKeepsReturnFieldsAndSerializesActualWorktreePath() throws Exception {
        java.nio.file.Files.writeString(project.resolve(".gitignore"), ".code-agent/\nhome/\n");
        com.study.worktree.GitHelper.requireGit(project,"init");
        com.study.worktree.GitHelper.requireGit(project,"add",".gitignore");
        com.study.worktree.GitHelper.requireGit(project,"-c","user.name=Test","-c","user.email=test@example.invalid","commit","-m","initial");
        var worktrees=new com.study.worktree.WorktreeManager(project,List.of());
        var client=new com.study.team.ScriptedClient(com.study.team.ScriptedClient.done("task complete"));
        var parent=new Agent(client,new com.study.tool.ToolRegistry(),"test",com.study.permission.PermissionEngine.create(project,project.resolve("home")),
                null,"",null,null,List.of(),com.study.hook.HookEngine.empty(),new com.study.hook.HookRuntime(),0,false,false,"",project,"session_a");
        try(var tasks=new com.study.task.Manager();var manager=new com.study.team.TeamManager(project.resolve("home"),project,worktrees,tasks,null)) {
            var created=manager.createTasks("session_a",parent.invocation().agentId(),"goal",List.of(
                    new com.study.team.TeamRequests.TaskInput("work","description",List.of("verified"),"alice")));
            var tool=new AgentTool(new Catalog(),tasks,true,project,worktrees,manager);
            var result=tool.execute(new AgentTool.Context(parent,new com.study.conversation.ConversationManager(),new CancelToken(),false),
                    Map.of("prompt","do work","description","work","isolation","worktree","teamName",created.teamName(),"name","alice"));
            assertFalse(result.error(),result.content());
            var output=new com.fasterxml.jackson.databind.ObjectMapper().readTree(result.content());
            var names=new java.util.HashSet<String>(); output.fieldNames().forEachRemaining(names::add);
            assertEquals(Set.of("memberName","agentId","worktree","backend","paneId"),names);
            assertEquals("alice",output.path("memberName").asText());
            assertTrue(java.nio.file.Files.isDirectory(Path.of(output.path("worktree").asText())));
            assertTrue(manager.coordinator().runner(output.path("agentId").asText()).orElseThrow().awaitStopped(5000));
        }
    }
    @Test
    void preservesPublicParametersAndRequiredFields() {
        var tool = new AgentTool(new Catalog(), null, true, Path.of("."));
        var schema = tool.schema();
        assertEquals("Agent", tool.name());
        assertEquals(Set.of("prompt", "description", "subagent_type", "name", "teamName",
                "isolation", "run_in_background"), ((Map<?, ?>) schema.get("properties")).keySet());
        assertEquals(List.of("prompt", "description", "isolation"), schema.get("required"));
        var isolation = (Map<?, ?>) ((Map<?, ?>) schema.get("properties")).get("isolation");
        assertEquals(List.of("workspace", "worktree"), isolation.get("enum"));
        assertTrue(tool.execute(Map.of()).error());
    }
}
