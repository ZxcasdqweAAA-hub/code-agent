package com.study.team;
import com.study.agent.RunOutcome;
import com.study.task.Manager;
import com.study.team.runtime.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
class TeamStopTest {
 @TempDir Path project;
 @Test void stopIsDurableAndMessagesCannotEnableLead() throws Exception {
  String team;
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
   team=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("a","d",List.of("ok"),"alice"))).teamId();
   manager.stopTeam(team);
   assertFalse(manager.repository().read(team).members().get("agent_lead").enabled());
   manager.coordinator().scan();
   assertEquals("STOPPED",manager.runtimeStatus(manager.repository().read(team).members().get("agent_lead")));
  }
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
   assertFalse(manager.repository().read(team).members().get("agent_lead").enabled());
   manager.enableLeadForUser("session_a");
   assertTrue(manager.repository().read(team).members().get("agent_lead").enabled());
  }
 }
 @Test void stoppedWaitingTaskBecomesFailedAndCanBeReassigned() throws Exception {
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null)) {
   var created=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("a","d",List.of("ok"),"alice")));
   String task=created.tasks().getFirst().taskId();TeamCompletionDeliveryTest.bind(manager.repository(),created.teamId(),task);
   var run=new RunKey("run_wait","agent_a",new TaskKey(task,1),RunPurpose.TASK);
   manager.recordStarted(created.teamId(),run);manager.recordResult(created.teamId(),run,RunEnd.WAITING_MESSAGE,"","");
   manager.stopMember(created.teamId(),"agent_a");
   assertEquals(com.study.team.tasks.Status.FAILED,manager.repository().read(created.teamId()).tasks().get(task).status());
   var lead=new com.study.agent.AgentInvocation("session_a","agent_lead",false,project,com.study.permission.Mode.DEFAULT);
   assertEquals(2,manager.assign(lead,task,1,"bob","continue stopped work").get("attempt"));
  }
 }
 @Test void cancellationRetainsSlotUntilSlowExecutionReallyExits() throws Exception {
  var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var runs=new AtomicInteger();
  try(var runner=new AgentMailboxRunner("agent_a",false,(ticket,control,cancel)->{
   runs.incrementAndGet();entered.countDown();assertTrue(release.await(5,TimeUnit.SECONDS));
   return new RunOutcome(RunEnd.SUCCEEDED,"done","");
  },(key,result)->{})) {
   runner.assign(new TaskKey("task_a",1));assertTrue(entered.await(5,TimeUnit.SECONDS));
   runner.stop();runner.signal(1);
   assertFalse(runner.state().enabled());assertNotNull(runner.state().activeRunId());
   assertFalse(runner.awaitStopped(10));
   release.countDown();assertTrue(runner.awaitStopped(5000));
   assertEquals(1,runs.get());assertEquals(RunEnd.CANCELLED,runner.state().lastOutcome().end());
  } finally {release.countDown();}
 }
}
