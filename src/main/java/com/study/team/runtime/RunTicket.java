package com.study.team.runtime;
public record RunTicket(RunKey key, long pendingSequence, long consumedSequence) {
    public RunTicket { if (key == null || consumedSequence < 0 || pendingSequence < consumedSequence) throw new IllegalArgumentException("Invalid run ticket"); }
}
