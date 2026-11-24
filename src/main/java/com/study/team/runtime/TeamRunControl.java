package com.study.team.runtime;
import java.util.HashSet;
import java.util.Set;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
public final class TeamRunControl {
    private final LongSupplier pending;
    private final LongSupplier consumed;
    private final LongConsumer acknowledge;
    private final Set<String> waitCalls = new HashSet<>();
    private long waitSequence;
    public TeamRunControl(LongSupplier pending, LongSupplier consumed, LongConsumer acknowledge) {
        this.pending = pending; this.consumed = consumed; this.acknowledge = acknowledge;
    }
    /** Called only after the corresponding send has durably succeeded. */
    public synchronized void requestWait(String toolCallId) {
        if (toolCallId == null || toolCallId.isBlank()) throw new IllegalArgumentException("Tool call ID is required");
        if (waitCalls.isEmpty()) waitSequence = consumed.getAsLong();
        waitCalls.add(toolCallId);
    }
    public void consumed(long sequence) { acknowledge.accept(sequence); }
    /** Only called after the entire tool batch is durably saved. */
    public synchronized boolean shouldWaitAtBoundary() {
        if (waitCalls.isEmpty()) return false;
        waitCalls.clear();
        // A message delivered/consumed after the request also satisfies the wait.
        return pending.getAsLong() <= waitSequence && consumed.getAsLong() <= waitSequence;
    }
}
