package com.study.tui;
import com.study.tui.tea.Program;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamUiEventTest {
    @TempDir Path project;
    @Test void idleWakeRunsWhileInputIsBlockedAndUserInputQueuesUntilExit() throws Exception {
        var autoEntered=new CountDownLatch(1);var finishAuto=new CountDownLatch(1);var userDone=new CountDownLatch(1);
        var sink=new AtomicReference<java.util.function.Consumer<TeamUiEvent>>();
        var active=new AtomicInteger();var max=new AtomicInteger();var sequence=new CopyOnWriteArrayList<String>();
        var model=new CodeAgentModel(List.of(),"",new ToolRegistry(),null,null,project) {
            @Override public void attachTeamEvents(java.util.function.Consumer<TeamUiEvent> events,CliIo io){sink.set(events);}
            @Override public boolean canTeamWake(TeamUiEvent.TeamWake wake){return wake.sessionId().equals("current");}
            @Override public void runTeamWake(TeamUiEvent.TeamWake wake,CliIo io){
                max.accumulateAndGet(active.incrementAndGet(),Math::max);sequence.add("auto");autoEntered.countDown();
                try{assertTrue(finishAuto.await(5,TimeUnit.SECONDS));}catch(InterruptedException e){Thread.currentThread().interrupt();}
                finally{active.decrementAndGet();}
            }
            @Override public void submitLine(String text,CliIo io){
                if(text.equals("/exit")){quit();return;}
                max.accumulateAndGet(active.incrementAndGet(),Math::max);sequence.add(text);active.decrementAndGet();userDone.countDown();
            }
        };
        var io=new BlockingCliIo();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var program=executor.submit(()->new Program(model,io).run());
            assertNotNull(io.prompts.poll(5,TimeUnit.SECONDS));
            sink.get().accept(new TeamUiEvent.TeamWake("old","team","lead"));
            sink.get().accept(new TeamUiEvent.TeamWake("current","team","lead"));
            assertTrue(autoEntered.await(5,TimeUnit.SECONDS));io.inputs.add("user request");finishAuto.countDown();
            assertTrue(userDone.await(5,TimeUnit.SECONDS));assertNotNull(io.prompts.poll(5,TimeUnit.SECONDS));io.inputs.add("/exit");
            program.get(5,TimeUnit.SECONDS);assertEquals(List.of("auto","user request"),sequence);
            assertEquals(1,max.get());assertEquals(1,io.maximumReaders.get());
        }finally{finishAuto.countDown();}
    }
}
