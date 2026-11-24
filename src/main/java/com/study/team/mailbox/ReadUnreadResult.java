package com.study.team.mailbox;

import java.util.List;

public record ReadUnreadResult(List<Message> messages) {
    public ReadUnreadResult {
        messages = messages == null ? List.of() : List.copyOf(messages);
    }
}
