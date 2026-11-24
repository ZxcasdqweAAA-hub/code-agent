package com.study.agent;

import com.study.conversation.Message;
import com.study.llm.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForkTest {
    @Test
    void preservesReasoningOnCopiedAssistantMessages() {
        var original = Message.assistantWithToolCalls("", List.of(new ToolCall("call", "Read", "{}")), " keep\nthis ");
        var finalAnswer = Message.assistant("done", "final reasoning");
        var forked = Fork.buildForkedMessages(List.of(original,
                Message.toolResults(List.of(new com.study.llm.ToolResult("call", "ok", false))), finalAnswer), "next");
        assertEquals(original, forked.getFirst());
        assertEquals(finalAnswer, forked.get(2));
    }

    @Test
    void buildsForkedMessagesWithBoilerplate() {
        List<Message> messages = Fork.buildForkedMessages(List.of(Message.user("hello")), "do work");

        assertEquals(2, messages.size());
        assertTrue(messages.getLast().content().contains(Fork.FORK_BOILERPLATE_TAG));
        assertTrue(Fork.isForkContext(messages));
    }

    @Test
    void addsPlaceholderForUnpairedToolCalls() {
        List<Message> messages = Fork.buildForkedMessages(List.of(
                Message.assistantWithToolCalls("", List.of(new ToolCall("call-1", "ReadFile", "{}")))
        ), "continue");

        assertEquals("tool", messages.get(1).role());
        assertEquals("call-1", messages.get(1).toolResults().getFirst().toolCallId());
    }
}
