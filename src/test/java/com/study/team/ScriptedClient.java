package com.study.team;
import com.study.llm.*;
import java.util.*;
import java.util.concurrent.*;
public final class ScriptedClient implements LlmClient {
    private final Queue<List<StreamEvent>> scripts = new ConcurrentLinkedQueue<>();
    public final List<Request> requests = new CopyOnWriteArrayList<>();
    @SafeVarargs public ScriptedClient(List<StreamEvent>... scripts) { this.scripts.addAll(List.of(scripts)); }
    public static List<StreamEvent> done(String text) { return List.of(new StreamEvent.TextDelta(text), new StreamEvent.StreamEnd("stop",0,0)); }
    public String name() { return "fake"; } public String model() { return "fake"; }
    public LlmStream stream(Request request) {
        requests.add(request);
        var script = scripts.poll();
        if (script == null) throw new IllegalStateException("Unexpected model request");
        var events = new LinkedBlockingQueue<StreamEvent>(script);
        return new LlmStream() {
            public BlockingQueue<StreamEvent> events() { return events; }
            public void cancel() {} public boolean isCancelled() { return false; } public void close() {}
        };
    }
}
