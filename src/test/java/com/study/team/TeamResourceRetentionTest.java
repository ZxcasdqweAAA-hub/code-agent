package com.study.team;
import com.study.agent.*;
import com.study.permission.*;
import com.study.subagent.Catalog;
import com.study.task.Manager;
import com.study.team.mailbox.Mailbox;
import com.study.team.session.TeamSessionStore;
import com.study.team.tasks.ReviewStatus;
import com.study.tool.ToolRegistry;
import com.study.worktree.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamResourceRetentionTest {
 @TempDir Path project;
 @Test void completionAndArchivalRetainDirtyFilesUnmergedCommitReportAndSession() throws Exception {
  Files.writeString(project.resolve(".gitignore"),".code-agent/\nhome/\n");
  GitHelper.requireGit(project,"init");GitHelper.requireGit(project,"add",".gitignore");
  GitHelper.requireGit(project,"-c","user.name=Test","-c","user.email=test@example.invalid","commit","-m","initial");
  var worktrees=new WorktreeManager(project,List.of());
  var parent=new Agent(new ScriptedClient(ScriptedClient.done("report")),new ToolRegistry(),"test",PermissionEngine.create(project,project.resolve("home")),null,"",null,null,List.of(),com.study.hook.HookEngine.empty(),new com.study.hook.HookRuntime(),0,false,false,"",project,"session_a");
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,worktrees,tasks,null);
      var lead=TeamSessionStore.create(project.resolve(".code-agent/sessions/lead"),"fake")) {
   var created=manager.createTasks("session_a",parent.invocation().agentId(),"goal",List.of(new TeamRequests.TaskInput("work","d",List.of("ok"),"alice")));
   var spawned=manager.spawnTeammate(manager.get(created.teamName()).orElseThrow(),parent,new Catalog().forkDefinition(),"alice","do",List.of());
   assertTrue(manager.coordinator().runner(spawned.info().agentId()).orElseThrow().awaitStopped(5000));
   Path wt=spawned.worktree().path();Files.writeString(wt.resolve("result.txt"),"committed result");
   GitHelper.requireGit(wt,"add","result.txt");GitHelper.requireGit(wt,"-c","user.name=Test","-c","user.email=test@example.invalid","commit","-m","member result");
   String commit=GitHelper.headSha(wt);Files.writeString(wt.resolve("draft.txt"),"uncommitted result");
   var task=manager.repository().read(created.teamId()).tasks().values().iterator().next();
   manager.review(parent.invocation(),task.id(),1,ReviewStatus.PASSED,"isolated fixture output checked",List.of(wt.resolve("result.txt").toString()));
   manager.dispatchPending(created.teamId());TeamSessionStore.consume(lead.conversation(),new Mailbox(manager.repository(),created.teamId()),parent.invocation().agentId());
   manager.finish(parent.invocation(),"isolated fixture accepted",List.of(commit));manager.delete(created.teamName(),false);
   assertEquals("uncommitted result",Files.readString(wt.resolve("draft.txt")));assertEquals(commit,GitHelper.headSha(wt));
   assertNotEquals(commit,GitHelper.headSha(project));assertTrue(Files.isRegularFile(Path.of(task.result().artifacts().getFirst())));
   assertTrue(Files.isRegularFile(Path.of(spawned.info().sessionDir()).resolve("conversation.jsonl")));
   assertTrue(TeamManager.hasSavedTeams(project));
  }
 }
}
