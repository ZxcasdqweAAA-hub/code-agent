package com.study.agent;

import com.study.conversation.Message;
import com.study.llm.ToolCall;
import com.study.llm.ToolResult;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public final class Fork {
    public static final String FORK_BOILERPLATE_TAG = "<fork_boilerplate>";
    public static final String FORK_BOILERPLATE = """
            <fork_boilerplate>
            You are a forked worker. You are not the main Agent.
            Rules:
            1. Do not start another Agent.
            2. Do not ask the user questions.
            3. Stay within the delegated task.
            4. Finish with a concise report.
            </fork_boilerplate>

            """;

    private Fork() {
    }

    public static List<Message> buildForkedMessages(List<Message> parentMessages, String task) {
        List<Message> out = new ArrayList<>();
        if (parentMessages != null) {
            for (Message message : parentMessages) {
                out.add(copy(message));
            }
        }
        addMissingToolResults(out);
        out.add(Message.user(FORK_BOILERPLATE + (task == null ? "" : task)));
        return List.copyOf(out);
    }

    public static boolean isForkContext(List<Message> messages) {
        if (messages == null) {
            return false;
        }
        for (Message message : messages) {
            if (message.content().contains(FORK_BOILERPLATE_TAG)) {
                return true;
            }
        }
        return false;
    }

    private static Message copy(Message message) {
        return new Message(message.role(), message.content(), message.toolCalls(), message.toolResults(), message.reasoningContent());
    }

    private static void addMissingToolResults(List<Message> messages) {
        Set<String> consumed = new HashSet<>();
        for (Message message : messages) {
            for (ToolResult result : message.toolResults()) {
                consumed.add(result.toolCallId());
            }
        }
        List<ToolResult> missing = new ArrayList<>();
        for (Message message : messages) {
            for (ToolCall call : message.toolCalls()) {
                if (!consumed.contains(call.id())) {
                    missing.add(new ToolResult(call.id(), "[forked, skipped]", true));
                }
            }
        }
        if (!missing.isEmpty()) {
            messages.add(Message.toolResults(missing));
        }
    }
}
