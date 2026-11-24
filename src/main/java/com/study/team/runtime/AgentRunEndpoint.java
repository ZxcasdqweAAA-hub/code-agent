package com.study.team.runtime;
import com.study.agent.*;
@FunctionalInterface
public interface AgentRunEndpoint {
    /** Returns only after this run has stopped writing its session. */
    RunOutcome run(RunTicket ticket, TeamRunControl control, CancelToken cancel) throws Exception;
}
