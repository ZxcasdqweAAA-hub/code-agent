package com.study.team;
import com.study.Main;
import com.study.task.*;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class TeamWiringTest {
 @TempDir Path project;
 @Test void newToolsDoNotReplaceOrdinaryQueriesAndCloseReleasesOwner() throws Exception {
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
   var registry=new ToolRegistry();var get=new TaskGetTool(tasks);var list=new TaskListTool(tasks);
   registry.register(get);registry.register(list);registry.register(new TaskStopTool(tasks));registry.register(new TaskRespondTool(tasks));
   Main.registerTeamTools(registry,manager);
   assertSame(get,registry.get("TaskGet").orElseThrow());assertSame(list,registry.get("TaskList").orElseThrow());
   assertTrue(registry.get("TeamCreate").isEmpty());assertTrue(registry.get("TeamDelete").isEmpty());
   assertTrue(registry.get("TaskCreate").isPresent());assertTrue(registry.get("SendMessage").isPresent());
   manager.createTasks("session_a","agent_a","goal",List.of(new TeamRequests.TaskInput("task","d",List.of("ok"),"alice")));
   manager.coordinator();assertTrue(TeamManager.hasSavedTeams(project));
  }
  try(var repository=new TeamRepository(project)) {assertEquals(1,repository.list().size());}
 }
 @Test void legacyUserHomeDataIsNeverScheduledOrDeleted() throws Exception {
  var legacy=project.resolve("home/.code-agent/teams/legacy/config.json");Files.createDirectories(legacy.getParent());Files.writeString(legacy,"legacy fixture");
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
   assertTrue(manager.list().isEmpty());manager.coordinator().scan();assertEquals("legacy fixture",Files.readString(legacy));
  }
 }
}
