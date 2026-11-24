package com.study.session;

import com.study.conversation.Message;
import com.study.task.BackgroundAgentState;
import java.util.List;
import java.util.Set;

public record SessionRecovery(List<Message> messages, List<Message> repairs,
                              Set<String> deliveredTaskIds, BackgroundAgentState taskState,
                              Set<String> deliveredTeamMessageIds) {
    public SessionRecovery {
        messages = List.copyOf(messages);
        repairs = List.copyOf(repairs);
        deliveredTaskIds = Set.copyOf(deliveredTaskIds);
        deliveredTeamMessageIds = Set.copyOf(deliveredTeamMessageIds);
    }
    public SessionRecovery(List<Message> messages, List<Message> repairs,
                           Set<String> deliveredTaskIds, BackgroundAgentState taskState) {
        this(messages, repairs, deliveredTaskIds, taskState, Set.of());
    }
}
