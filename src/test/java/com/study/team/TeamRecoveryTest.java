package com.study.team;
import com.study.agent.*;
import com.study.permission.*;
import com.study.subagent.Catalog;
import com.study.task.Manager;
import com.study.team.mailbox.*;
import com.study.team.runtime.*;
import com.study.team.session.TeamSessionStore;
import com.study.tool.ToolRegistry;
import com.study.worktree.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamRecoveryTest {
 @TempDir Path project;
 Agent parent(ScriptedClient client,String session) {
  return new Agent(client,new ToolRegistry(),"test",PermissionEngine.create(project,project.resolve("home")),null,"saved lead",null,null,List.of(),
   com.study.hook.HookEngine.empty(),new com.study.hook.HookRuntime(),0,false,false,"",project,session);
 }
 void init() throws Exception {
  Files.writeString(project.resolve(".gitignore"),".code-agent/\nhome/\n");
  GitHelper.requireGit(project,"init");GitHelper.requireGit(project,"add",".gitignore");
  GitHelper.requireGit(project,"-c","user.name=Test","-c","user.email=test@example.invalid","commit","-m","initial");
 }
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"model","session","worktree","writer"})
 void unavailableRecoveryDisablesMemberAndPreservesArtifacts(String unavailable) throws Exception {
  init();var wt=new WorktreeManager(project,List.of());String team,member;MemberState saved;
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,wt,tasks,null)) {
   var lead=parent(new ScriptedClient(ScriptedClient.done("saved report")),"session_a");
   var created=manager.createTasks("session_a",lead.invocation().agentId(),"goal",List.of(new TeamRequests.TaskInput("work","d",List.of("ok"),"alice")));
   team=created.teamId();member=manager.spawnTeammate(manager.get(team).orElseThrow(),lead,new Catalog().forkDefinition(),"alice","work",List.of("ReadFile")).info().agentId();
   assertTrue(manager.coordinator().runner(member).orElseThrow().awaitStopped(5000));
   saved=manager.repository().read(team).members().get(member);
   if(!unavailable.equals("writer")) manager.repository().transact(team,before->{
    var members=new LinkedHashMap<>(before.members());
    members.put(member,new MemberState(saved.agentId(),saved.name(),saved.role(),saved.taskId(),saved.responsibility(),
     unavailable.equals("session")?project.resolve(".code-agent/sessions/missing").toString():saved.sessionDir(),
     unavailable.equals("worktree")?project.resolve(".code-agent/worktrees/missing").toString():saved.worktreePath(),
     saved.branch(),saved.definition(),saved.permissionMode(),saved.allowedTools(),unavailable.equals("model")?"unavailable-model":saved.model(),true,saved.creationState(),saved.lastRun()));
    return new TeamMutation.Change<>(new TeamSnapshot(before.team(),members,before.tasks(),before.outbox()),null);
   });
  }
  byte[] history=Files.readAllBytes(Path.of(saved.sessionDir()).resolve("conversation.jsonl"));
  try(var held=unavailable.equals("writer")?TeamSessionStore.open(Path.of(saved.sessionDir()),"fake"):null;
      var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,wt,tasks,null)) {
   var client=new ScriptedClient();var warnings=manager.coordinator().restore(parent(client,"session_a"));
   assertEquals(1,warnings.size());assertTrue(warnings.getFirst().contains("recovery stopped"));
   assertFalse(manager.repository().read(team).members().get(member).enabled());
   assertTrue(manager.coordinator().runner(member).isEmpty());assertEquals(0,client.requests.size());
   assertTrue(Files.isRegularFile(manager.repository().memberDir(team,member).resolve("recovery-error.json")));
   assertTrue(Files.isDirectory(Path.of(saved.worktreePath())));
   assertArrayEquals(history,Files.readAllBytes(Path.of(saved.sessionDir()).resolve("conversation.jsonl")));
   var result=manager.repository().read(team).tasks().get(saved.taskId()).result();
   assertNotNull(result);assertEquals("saved report",result.report());
   for(String artifact:result.artifacts()) assertTrue(Files.isRegularFile(Path.of(artifact)));
  }
 }
 @Test void completedRestoresOriginalSessionWithoutIdleRequests() throws Exception {
  init();var wt=new WorktreeManager(project,List.of());String team,member,task;
  var first=new ScriptedClient(ScriptedClient.done("first report"));
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,wt,tasks,null)) {
   var lead=parent(first,"session_a");
   var created=manager.createTasks("session_a",lead.invocation().agentId(),"goal",List.of(new TeamRequests.TaskInput("work","description",List.of("ok"),"alice")));
   team=created.teamId();task=created.tasks().getFirst().taskId();
   var spawned=manager.spawnTeammate(manager.get(created.teamName()).orElseThrow(),lead,new Catalog().forkDefinition(),"alice","work",List.of("SendMessage"));
   member=spawned.info().agentId();assertTrue(manager.coordinator().runner(member).orElseThrow().awaitStopped(5000));
  }
  var second=new ScriptedClient(ScriptedClient.done("reply"));
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,wt,tasks,null)) {
   assertTrue(manager.coordinator().restore(parent(second,"unrelated_session")).isEmpty());
   assertTrue(manager.coordinator().runner(member).isEmpty());
   var warnings=manager.coordinator().restore(parent(second,"session_a"));assertTrue(warnings.isEmpty(),warnings.toString());
   manager.coordinator().scan();assertEquals(0,second.requests.size());
   var state=manager.repository().read(team);var saved=state.members().get(member);
   new Mailbox(manager.repository(),team).write(state.team().leadId(),member,MessageType.TEXT,"","explain",Map.of());
   manager.coordinator().scan();assertTrue(manager.coordinator().runner(member).orElseThrow().awaitStopped(5000));
   assertEquals(1,second.requests.size());assertEquals(1,manager.repository().read(team).outbox().size());
   assertEquals(com.study.team.tasks.Status.COMPLETED,manager.repository().read(team).tasks().get(task).status());
   assertTrue(Files.readString(Path.of(saved.sessionDir()).resolve("conversation.jsonl")).contains("explain"));
  }
 }
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
 void interruptedOrWaitingTaskRestoresSameAttemptAndStoppedMemberDoesNot(boolean waiting) throws Exception {
  init();var wt=new WorktreeManager(project,List.of());String team,member,task;Path memberSession;
  var setup=new ScriptedClient(ScriptedClient.done("report"));
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,wt,tasks,null)) {
   var lead=parent(setup,"session_a");var created=manager.createTasks("session_a",lead.invocation().agentId(),"goal",List.of(new TeamRequests.TaskInput("work","d",List.of("ok"),"alice")));
   team=created.teamId();task=created.tasks().getFirst().taskId();
   member=manager.spawnTeammate(manager.get(team).orElseThrow(),lead,new Catalog().forkDefinition(),"alice","do",List.of("ReadFile")).info().agentId();
   assertTrue(manager.coordinator().runner(member).orElseThrow().awaitStopped(5000));
   manager.assign(lead.invocation(),task,1,"bob","retry with fresh member");
   // Isolated synthetic restart fixture: restore the original assignment as interrupted attempt 2.
   manager.repository().transact(team,before->{
    var old=before.tasks().get(task);var map=new LinkedHashMap<>(before.tasks());
    map.put(task,new com.study.team.tasks.Task(old.id(),old.title(),old.description(),"alice",com.study.team.tasks.Status.RUNNING,List.of(),List.of(),old.createdAt(),old.updatedAt(),old.acceptanceCriteria(),new com.study.team.tasks.Assignment("alice",member),2,com.study.team.tasks.Review.pending(2),null,old.results(),old.reviews(),"retry"));
    var members=new LinkedHashMap<>(before.members());members.put(member,members.get(member).withLastRun(new com.study.team.tasks.AttemptResult(2,"run_interrupted",waiting?"WAITING_MESSAGE":"RUNNING","",List.of(),List.of(),"",0)));
    return new TeamMutation.Change<>(new TeamSnapshot(before.team(),members,map,before.outbox()),null);
   });
   var dir=Path.of(manager.repository().read(team).members().get(member).sessionDir());
   memberSession=dir;
   try(var store=TeamSessionStore.open(dir,"fake")) { fail("Registered endpoint must retain its writer lock"); }
   catch(java.io.IOException expected) { assertNotNull(expected.getMessage()); }
  }
  if(!waiting) try(var store=TeamSessionStore.open(memberSession,"fake")) {
   store.conversation().addAssistantWithToolCalls("interrupted fixture",List.of(new com.study.llm.ToolCall("interrupted_edit","WriteFile","{}")));
  }
  var resumed=new ScriptedClient(ScriptedClient.done("recovered report"));
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,wt,tasks,null)) {
   var warnings=manager.coordinator().restore(parent(resumed,"session_a"));assertTrue(warnings.isEmpty(),warnings.toString());
   if(waiting) {
    assertEquals(0,resumed.requests.size());
    var leadId=manager.repository().read(team).team().leadId();
    new Mailbox(manager.repository(),team).write(leadId,member,MessageType.TEXT,"","new information",Map.of());
    manager.coordinator().scan();
   }
   assertTrue(manager.coordinator().runner(member).orElseThrow().awaitStopped(5000));
   if(!waiting) assertTrue(resumed.requests.getFirst().messages().stream().flatMap(m->m.toolResults().stream()).anyMatch(r->r.toolCallId().equals("interrupted_edit")&&r.error()));
   assertEquals(1,resumed.requests.size());assertEquals(2,manager.repository().read(team).tasks().get(task).attempt());
   manager.stopMember(team,member);
  }
  var stopped=new ScriptedClient();
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,wt,tasks,null)) {
   manager.coordinator().restore(parent(stopped,"session_a"));assertTrue(manager.coordinator().runner(member).isEmpty());
   assertEquals(0,stopped.requests.size());
  }
 }
}
