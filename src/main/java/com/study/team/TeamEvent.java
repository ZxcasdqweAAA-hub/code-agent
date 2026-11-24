package com.study.team;
/** A complete replacement snapshot is one committed transaction, never a partial set of files. */
public record TeamEvent(int schemaVersion, String eventId, long revision, long at, TeamSnapshot snapshot) {
    public record Notification(String messageId, String from, String to, String taskId,
                               String content, String kind, boolean dispatched) {}
}
