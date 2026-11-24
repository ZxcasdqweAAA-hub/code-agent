package com.study.team;
import com.study.agent.*;
import com.study.permission.Mode;
import com.study.task.Manager;
import com.study.team.runtime.*;
import com.study.team.tasks.ReviewStatus;
import com.study.team.session.TeamSessionStore;
import com.study.team.mailbox.Mailbox;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamConcurrencyTest {
 @TempDir Path project;
 @Test void simultaneousMessagesDuringExitUseOneSuccessorAndOldRunCannotOverwrite() throws Exception {
  var entered=new CountDownLatch(1);var exit=new CountDownLatch(1);var secondDone=new CountDownLatch(1);var reports=new CopyOnWriteArrayList<RunKey>();
  var active=new AtomicInteger();var max=new AtomicInteger();var count=new AtomicInteger();
  try(var runner=new AgentMailboxRunner("agent_a",false,(ticket,control,cancel)->{
   max.accumulateAndGet(active.incrementAndGet(),Math::max);
   try{control.consumed(ticket.pendingSequence());if(count.incrementAndGet()==1){entered.countDown();assertTrue(exit.await(5,TimeUnit.SECONDS));}
    return new RunOutcome(RunEnd.SUCCEEDED,"report","");}finally{active.decrementAndGet();}
  },(key,result)->{reports.add(key);if(reports.size()==2)secondDone.countDown();})) {
   runner.assign(new TaskKey("task_a",1));assertTrue(entered.await(5,TimeUnit.SECONDS));
   try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
    var barrier=new CyclicBarrier(3);var a=pool.submit(()->{barrier.await();runner.signal(1);return null;});
    var b=pool.submit(()->{barrier.await();runner.signal(2);return null;});barrier.await();a.get();b.get();
   }
   assertEquals(1,count.get());exit.countDown();
   assertTrue(secondDone.await(5,TimeUnit.SECONDS));
   assertTrue(runner.awaitStopped(5000));assertEquals(2,count.get());assertEquals(1,max.get());
   assertEquals(List.of(RunPurpose.TASK,RunPurpose.MESSAGE),reports.stream().map(RunKey::purpose).toList());
  }finally{exit.countDown();}
 }
 @Test void finishAndSendShareTheSameClosingBoundary() throws Exception {
  try(var tasks=new Manager();var manager=new TeamManager(project.resolve("home"),project,null,tasks,null);
      var lead=TeamSessionStore.create(project.resolve("lead"),"fake")) {
   var created=manager.createTasks("session_a","agent_lead","goal",List.of(new TeamRequests.TaskInput("work","d",List.of("ok"),"alice")));
   String team=created.teamId(),task=created.tasks().getFirst().taskId();TeamCompletionDeliveryTest.bind(manager.repository(),team,task);
   var old=new RunKey("run_old","agent_a",new TaskKey(task,1),RunPurpose.TASK);
   manager.recordStarted(team,old);
   var current=new RunKey("run_current","agent_a",new TaskKey(task,1),RunPurpose.TASK);manager.recordStarted(team,current);
   assertThrows(java.io.IOException.class,()->manager.recordResult(team,old,RunEnd.SUCCEEDED,"late", ""));
   manager.recordResult(team,current,RunEnd.SUCCEEDED,"done","");
   var caller=new AgentInvocation("session_a","agent_lead",false,project,Mode.DEFAULT);
   manager.review(caller,task,1,ReviewStatus.PASSED,"checked",List.of("evidence"));manager.dispatchPending(team);
   TeamSessionStore.consume(lead.conversation(),new Mailbox(manager.repository(),team),"agent_lead");
   // A send committed first blocks finishing until consumed.
   manager.send(caller,"lead","pending",null);assertThrows(TeamFailure.class,()->manager.finish(caller,"done",List.of("integration")));
   TeamSessionStore.consume(lead.conversation(),new Mailbox(manager.repository(),team),"agent_lead");
   var queued=new CountDownLatch(1);
   try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
    var result=manager.repository().inspect(team,before->{
     var send=pool.submit(()->{queued.countDown();return manager.send(caller,"lead","too late",null);});
     try{assertTrue(queued.await(5,TimeUnit.SECONDS));}catch(InterruptedException e){throw new java.io.IOException(e);}
     manager.finish(caller,"done",List.of("integration"));return send;
    });
    var failure=assertThrows(ExecutionException.class,()->result.get(5,TimeUnit.SECONDS));assertInstanceOf(TeamFailure.class,failure.getCause());
   }
   assertEquals(TeamStatus.COMPLETED,manager.repository().read(team).team().status());
   assertTrue(new Mailbox(manager.repository(),team).readUnread("agent_lead").messages().isEmpty());
  }
 }
}
