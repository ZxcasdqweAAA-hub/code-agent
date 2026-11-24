package com.study.agent;

import com.study.conversation.ConversationManager;
import com.study.conversation.Message;

import java.util.List;

public record TurnCheckpoint(List<Message> messagesBeforeTurn) {
    public TurnCheckpoint {
        messagesBeforeTurn = messagesBeforeTurn == null ? List.of() : List.copyOf(messagesBeforeTurn);
    }

    public static TurnCheckpoint capture(ConversationManager conversation) {
        return new TurnCheckpoint(conversation == null ? List.of() : conversation.getMessages());
    }
}
