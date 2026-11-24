package com.study.team.mailbox;

import java.util.Map;

public record Message(
        String id,
        String from,
        String to,
        MessageType type,
        String summary,
        String content,
        Map<String, Object> payload,
        long timestamp,
        boolean read,
        int schemaVersion,
        String teamId,
        String taskId,
        long sequence
) {
    public Message {
        id = id == null ? "" : id;
        from = from == null ? "" : from;
        to = to == null ? "" : to;
        type = type == null ? MessageType.TEXT : type;
        summary = summary == null ? "" : summary;
        content = content == null ? "" : content;
        payload = payload == null ? Map.of() : Map.copyOf(payload);
        timestamp = timestamp <= 0 ? System.currentTimeMillis() : timestamp;
        teamId = teamId == null ? "" : teamId;
        taskId = taskId == null ? "" : taskId;
        if (schemaVersion != 1 || sequence < 0) throw new IllegalArgumentException("Invalid message version");
    }

    public Message(String id, String from, String to, MessageType type, String summary, String content,
                   Map<String, Object> payload, long timestamp, boolean read) {
        this(id, from, to, type, summary, content, payload, timestamp, read, 1, "", "", 0);
    }

    public Message markRead() {
        return new Message(id, from, to, type, summary, content, payload, timestamp, true, schemaVersion, teamId, taskId, sequence);
    }
}
