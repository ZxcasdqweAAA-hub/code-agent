package com.study.tui;
import com.study.agent.CancelToken;
import com.study.tui.tea.Program;
import com.study.tool.ToolRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamTerminalTest {
    @TempDir Path project;
    @Test void approvalsUseTheSingleInputOwnerAndWakeIsNotAnAnswer() throws Exception {
        var entered=new CountDownLatch(1);var answered=new CountDownLatch(1);var result=new AtomicReference<String>();
        var sink=new AtomicReference<java.util.function.Consumer<TeamUiEvent>>();
        var model=new CodeAgentModel(List.of(),"",new ToolRegistry(),null,null,project) {
            @Override public void attachTeamEvents(java.util.function.Consumer<TeamUiEvent> events,CliIo io){sink.set(events);}
            @Override public void submitLine(String text,CliIo io){
                if(text.equals("/exit")){quit();return;}
                entered.countDown();result.set(io.readLine("请选择: "));answered.countDown();
            }
            @Override public boolean canTeamWake(TeamUiEvent.TeamWake wake){return false;}
        };
        var io=new BlockingCliIo();
        try(var executor=Executors.newVirtualThreadPerTaskExecutor()) {
            var program=executor.submit(()->new Program(model,io).run());
            assertNotNull(io.prompts.poll(5,TimeUnit.SECONDS));io.inputs.add("needs approval");
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            assertEquals("请选择: ",io.prompts.poll(5,TimeUnit.SECONDS));
            sink.get().accept(new TeamUiEvent.TeamWake("session","team","lead"));
            assertEquals(1,answered.getCount());assertNull(result.get());
            io.inputs.add("n");assertTrue(answered.await(5,TimeUnit.SECONDS));assertEquals("n",result.get());
            assertNotNull(io.prompts.poll(5,TimeUnit.SECONDS));io.inputs.add("/exit");
            program.get(5,TimeUnit.SECONDS);assertEquals(1,io.maximumReaders.get());
        }
    }
}
final class BlockingCliIo implements CliIo {
    final BlockingQueue<String> inputs=new LinkedBlockingQueue<>();
    final BlockingQueue<String> prompts=new LinkedBlockingQueue<>();
    final StringBuffer output=new StringBuffer();
    final AtomicInteger readers=new AtomicInteger(),maximumReaders=new AtomicInteger();
    public void print(String text){output.append(text);} public void println(String text){output.append(text).append('\n');}
    public void flush(){} public boolean confirm(String prompt,CancelToken cancel){return readLine(prompt).equals("y");}
    public String readLine(String prompt){
        maximumReaders.accumulateAndGet(readers.incrementAndGet(),Math::max);prompts.add(prompt);
        try{return inputs.take();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new CliInterruptedException();}
        finally{readers.decrementAndGet();}
    }
}
