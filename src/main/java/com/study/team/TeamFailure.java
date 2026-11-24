package com.study.team;
import java.io.IOException;
import java.util.Map;
public final class TeamFailure extends IOException {
    private final String code;
    private final Map<String, Object> details;
    public TeamFailure(String code, String message) { this(code, message, Map.of()); }
    public TeamFailure(String code, String message, Map<String, Object> details) {
        super(message); this.code = code; this.details = Map.copyOf(details);
    }
    public String code() { return code; }
    public Map<String, Object> details() { return details; }
}
