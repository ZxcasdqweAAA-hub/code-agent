package com.study.session;
import com.study.conversation.Message;
public record TeamDelivery(String teamId, String messageId, String from, Message message) {
    public TeamDelivery {
        if (teamId == null || teamId.isBlank() || messageId == null || messageId.isBlank()
                || from == null || from.isBlank() || message == null || !"user".equals(message.role()))
            throw new IllegalArgumentException("Invalid team delivery");
    }
    public String key() { return teamId + ":" + messageId; }
}
