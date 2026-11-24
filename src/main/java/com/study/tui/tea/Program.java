package com.study.tui.tea;

import com.study.tui.*;
import com.study.agent.CancelToken;
import org.jline.terminal.TerminalBuilder;
import java.util.*;
import java.util.concurrent.*;

/** One controller, one input owner and at most one foreground model job. */
public final class Program {
    private final CodeAgentModel model;
    private final CliIo suppliedIo;
    public Program(CodeAgentModel model) { this(model,null); }
    public Program(CodeAgentModel model,CliIo suppliedIo) { this.model=model; this.suppliedIo=suppliedIo; }
    public void run() {
        try {
            if(suppliedIo!=null) { runLoop(suppliedIo); return; }
            try(var io=new JLineCliIo(TerminalBuilder.builder().system(true).build(),model::completionNames)) { runLoop(io); }
        } catch(Exception e) { System.err.println("终端启动失败: "+e.getMessage()); }
        finally { model.close(); }
    }
    private void runLoop(CliIo delegate) throws InterruptedException {
        var events=new LinkedBlockingQueue<TeamUiEvent>();
        var prompts=new LinkedBlockingQueue<String>();
        var io=new EventIo(delegate,events);
        var worker=Executors.newSingleThreadExecutor(Thread.ofVirtual().name("foreground-turn-",0).factory());
        Thread input=Thread.ofVirtual().name("terminal-input-owner").start(()->{
            try {
                while(!Thread.currentThread().isInterrupted()) {
                    String prompt=prompts.take();
                    events.put(new TeamUiEvent.UserLine(delegate.readLine(prompt)));
                }
            } catch(CliInterruptedException | CliEofException e) { events.offer(new TeamUiEvent.Quit()); }
            catch(InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        model.attachTeamEvents(events::offer,io);
        delegate.println(model.banner().stripTrailing());
        prompts.add(JLineCliIo.PROMPT);
        boolean inputOutstanding=true;
        boolean busy=false;
        long runId=0;
        var lines=new ArrayDeque<String>();
        TeamUiEvent.TeamWake pendingWake=null;
        TeamUiEvent.ApprovalRequested approval=null;
        try {
            while(!model.quitRequested()) {
                var event=events.take();
                if(event instanceof TeamUiEvent.Quit) { model.quit(); break; }
                if(event instanceof TeamUiEvent.UserLine line) {
                    inputOutstanding=false;
                    if(approval!=null) { approval.answer().complete(line.text()); approval=null; }
                    else if(line.text()!=null && !line.text().isBlank()) {
                        if(busy && (line.text().strip().startsWith("/task ") || line.text().strip().startsWith("/team stop "))) model.submitLine(line.text(),io);
                        else lines.addLast(line.text());
                    }
                } else if(event instanceof TeamUiEvent.TeamWake wake) { pendingWake=wake; }
                else if(event instanceof TeamUiEvent.ApprovalRequested request) {
                    if(approval!=null) { request.answer().completeExceptionally(new IllegalStateException("Another input request is pending")); }
                    else { approval=request; if(inputOutstanding) delegate.printAbove(request.prompt()); }
                } else if(event instanceof TeamUiEvent.RunFinished done && done.runId()==runId) {
                    busy=false;
                    if(done.error()!=null) delegate.printAbove("错误: "+done.error().getMessage());
                }
                if(!busy && approval==null) {
                    String next=lines.pollFirst();
                    TeamUiEvent.TeamWake wake=pendingWake;
                    if(next!=null || wake!=null && model.canTeamWake(wake)) {
                        busy=true; long current=++runId; pendingWake=null;
                        worker.submit(()->{
                            Throwable error=null;
                            try { if(next!=null) model.submitLine(next,io); else model.runTeamWake(wake,io); }
                            catch(Throwable failure) { error=failure; }
                            finally { events.offer(new TeamUiEvent.RunFinished(current,error)); }
                        });
                    } else pendingWake=null;
                }
                if(model.quitRequested()) break;
                if(!inputOutstanding && (approval!=null || !busy)) {
                    prompts.add(approval==null?JLineCliIo.PROMPT:approval.prompt()); inputOutstanding=true;
                }
            }
        } finally {
            if(approval!=null) approval.answer().completeExceptionally(new CliEofException());
            io.closeInput(); model.attachTeamEvents(null,null); model.cancelActiveTurn(); input.interrupt();
            worker.shutdown();
            if(!worker.awaitTermination(5,TimeUnit.SECONDS)) worker.shutdownNow();
            input.join(1000);
        }
    }
    private static final class EventIo implements CliIo {
        private final CliIo output;
        private final BlockingQueue<TeamUiEvent> events;
        private final Set<CompletableFuture<String>> pending=ConcurrentHashMap.newKeySet();
        private volatile boolean closed;
        EventIo(CliIo output,BlockingQueue<TeamUiEvent> events) { this.output=output; this.events=events; }
        public void print(String text){output.print(text);} public void println(String text){output.println(text);}
        public void printAbove(String text){output.printAbove(text);} public void flush(){output.flush();}
        public void setActiveCancel(CancelToken cancel){output.setActiveCancel(cancel);} public void clearActiveCancel(){output.clearActiveCancel();}
        public String readLine(String prompt) {
            var answer=new CompletableFuture<String>(); pending.add(answer);
            try {
                if(closed) throw new CliEofException();
                events.offer(new TeamUiEvent.ApprovalRequested(prompt,answer)); return answer.get();
            } catch(InterruptedException e){Thread.currentThread().interrupt();throw new CliInterruptedException();}
            catch(ExecutionException e){throw new CliEofException();}
            finally{pending.remove(answer);}
        }
        public boolean confirm(String prompt,CancelToken cancel) {
            while(cancel==null || !cancel.isCancelled()) {
                String value=readLine(prompt).strip().toLowerCase(Locale.ROOT);
                if(Set.of("y","yes").contains(value)) return true;
                if(Set.of("n","no").contains(value)) return false;
                println("请输入 y 或 n。");
            }
            return false;
        }
        void closeInput(){closed=true;pending.forEach(f->f.completeExceptionally(new CliEofException()));}
    }
}
