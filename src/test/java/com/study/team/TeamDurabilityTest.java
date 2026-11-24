package com.study.team;
import com.study.task.Manager;
import com.study.team.mailbox.*;
import com.study.team.runtime.*;
import com.study.team.session.TeamSessionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamDurabilityTest {
 @TempDir Path project;
 @Test void repositoryBoundariesNeverReportUncommittedSuccess() throws Exception {
  for(String boundary:List.of("beforeCommit","append","projection")) {
   Path root=project.resolve(boundary);Files.createDirectories(root);
   try(var repo=new TeamRepository(root,point->{if(point.equals(boundary))throw new IOException("injected "+point);})) {
    if(boundary.equals("projection")) assertEquals(1,repo.create(TeamRepositoryTest.initial(root)).team().revision());
    else assertThrows(IOException.class,()->repo.create(TeamRepositoryTest.initial(root)));
   }
   try(var repo=new TeamRepository(root)) {
    assertEquals(boundary.equals("projection")?1:0,repo.list().size());
   }
  }
 }
 @Test void inboxAndSessionBoundariesRecoverExactlyOneConversationCopy() throws Exception {
  for(String boundary:List.of("beforeInbox","afterInbox","beforeSession","afterSession","beforeAck","afterAck")) {
   Path root=project.resolve(boundary);String team;
   try(var tasks=new Manager();var manager=new TeamManager(root.resolve("home"),root,null,tasks,null)) {
    team=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("task","d",List.of("ok"),"alice"))).teamId();
    var fault=(Mailbox.Faults)point->{if(point.equals(boundary))throw new IOException("injected "+point);};
    var inbox=new Mailbox(manager.repository(),team,fault);
    if(boundary.endsWith("Inbox")) assertThrows(IOException.class,()->inbox.enqueue("msg_a","agent_a","agent_lead",MessageType.TEXT,"","payload",Map.of(),""));
    else inbox.enqueue("msg_a","agent_a","agent_lead",MessageType.TEXT,"","payload",Map.of(),"");
    if(boundary.equals("beforeInbox")) assertTrue(inbox.readUnread("agent_lead").messages().isEmpty());
    else try(var store=TeamSessionStore.create(root.resolve(".code-agent/sessions/session_a"),"fake")) {
     store.conversation().addUserMessage("initial task");
     if(boundary.endsWith("Inbox")) TeamSessionStore.consume(store.conversation(),new Mailbox(manager.repository(),team),"agent_lead");
     else assertThrows(IOException.class,()->TeamSessionStore.consume(store.conversation(),inbox,"agent_lead",fault));
    }
   }
   try(var tasks=new Manager();var manager=new TeamManager(root.resolve("home"),root,null,tasks,null)) {
    var inbox=new Mailbox(manager.repository(),team);
    if(boundary.equals("beforeInbox")) assertTrue(inbox.readUnread("agent_lead").messages().isEmpty());
    else try(var store=TeamSessionStore.open(root.resolve(".code-agent/sessions/session_a"),"fake")) {
     TeamSessionStore.consume(store.conversation(),inbox,"agent_lead");
     assertEquals(1,store.conversation().getMessages().stream().filter(m->m.content().contains("payload")).count(),boundary);
     assertTrue(inbox.readUnread("agent_lead").messages().isEmpty());
    }
   }
  }
 }
 @Test void notificationWrittenBeforeConfirmationIsRedeliveredAndDeduplicated() throws Exception {
  String team;
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null);
      var lead=TeamSessionStore.create(project.resolve(".code-agent/sessions/session_a"),"fake")) {
   var created=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("task","d",List.of("ok"),"alice")));
   team=created.teamId();var task=created.tasks().getFirst().taskId();TeamCompletionDeliveryTest.bind(manager.repository(),team,task);
   manager.recordResult(team,new RunKey("run_a","agent_a",new TaskKey(task,1),RunPurpose.TASK),RunEnd.SUCCEEDED,"report","");
   manager.deliveryFaults(point->{throw new IOException("lost notification confirmation");});
   assertThrows(IOException.class,()->manager.dispatchPending(team));
   TeamSessionStore.consume(lead.conversation(),new Mailbox(manager.repository(),team),"agent_lead");
   assertFalse(manager.repository().read(team).outbox().values().iterator().next().dispatched());
  }
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null);
      var lead=TeamSessionStore.open(project.resolve(".code-agent/sessions/session_a"),"fake")) {
   assertEquals(1,manager.dispatchPending(team));
   TeamSessionStore.consume(lead.conversation(),new Mailbox(manager.repository(),team),"agent_lead");
   assertEquals(1,lead.conversation().size());assertEquals(1,manager.repository().read(team).outbox().size());
  }
 }
}
