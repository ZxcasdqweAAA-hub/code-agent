package com.study.agent;
import com.study.team.runtime.RunEnd;
public record RunOutcome(RunEnd end, String report, String error) {
    public RunOutcome {
        if (end == null) throw new IllegalArgumentException("Run end is required");
        report = report == null ? "" : report; error = error == null ? "" : error;
    }
}
