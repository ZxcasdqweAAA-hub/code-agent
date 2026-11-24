package com.study.team.runtime;
import org.junit.jupiter.api.Test;
import java.util.concurrent.atomic.AtomicLong;
import static org.junit.jupiter.api.Assertions.*;
class TeamRunControlTest {
    @Test void waitsOnlyAfterRequestedAndAnyNewMessageSatisfiesWait() {
        var pending = new AtomicLong(3); var consumed = new AtomicLong(3);
        var control = new TeamRunControl(pending::get, consumed::get, consumed::set);
        assertFalse(control.shouldWaitAtBoundary());
        control.requestWait("call_a"); assertTrue(control.shouldWaitAtBoundary());
        control.requestWait("call_b"); pending.incrementAndGet(); assertFalse(control.shouldWaitAtBoundary());
        control.consumed(4);
        control.requestWait("call_c"); pending.incrementAndGet(); control.consumed(5);
        assertFalse(control.shouldWaitAtBoundary());
    }
}
