package com.study.conversation;
import com.study.llm.*;
import com.study.session.*;
import com.study.team.*;
import com.study.team.mailbox.*;
import com.study.team.session.TeamSessionStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class TeamDeliveryConversationTest {
    @TempDir Path project;
    @Test void consumesOnlyAfterClosedToolBatchAndReceiptSurvivesReopen() throws Exception {
        try (var repository = new TeamRepository(project)) {
            var mailbox = new Mailbox(repository, "team_a");
            var message = mailbox.write("agent_a", "agent_b", MessageType.TEXT, "", "hello", Map.of());
            Path session = project.resolve(".code-agent/sessions/session_b");
            try (var store = TeamSessionStore.create(session, "fake")) {
                var conversation = store.conversation();
                conversation.addAssistantWithToolCalls("", List.of(new ToolCall("call_a", "ReadFile", "{}")));
                assertEquals(0, TeamSessionStore.consume(conversation, mailbox, "agent_b").count());
                assertEquals(1, mailbox.readUnread("agent_b").messages().size());
                conversation.addToolResults(List.of(new ToolResult("call_a", "ok", false)));
                assertEquals(1, TeamSessionStore.consume(conversation, mailbox, "agent_b").count());
                assertTrue(mailbox.readUnread("agent_b").messages().isEmpty());
            }
            // Simulate replay of a delivery whose inbox deletion was not confirmed.
            mailbox.enqueue(message.id(), message.from(), message.to(), message.type(), "", message.content(), Map.of(), "");
            try (var reopened = TeamSessionStore.open(session, "fake")) {
                int size = reopened.conversation().size();
                assertEquals(1, TeamSessionStore.consume(reopened.conversation(), mailbox, "agent_b").count());
                assertEquals(size, reopened.conversation().size());
                assertTrue(mailbox.readUnread("agent_b").messages().isEmpty());
            }
        }
    }
    @Test void failedPersistenceDoesNotAcknowledgeOrUpdateMemory() throws Exception {
        try (var repository = new TeamRepository(project)) {
            var mailbox = new Mailbox(repository, "team_a");
            mailbox.write("agent_a", "agent_b", MessageType.TEXT, "", "hello", Map.of());
            var conversation = new ConversationManager();
            conversation.configureTeamDelivery(delivery -> { throw new IllegalStateException("disk unavailable"); }, Set.of());
            assertThrows(IllegalStateException.class, () -> TeamSessionStore.consume(conversation, mailbox, "agent_b"));
            assertEquals(0, conversation.size());
            assertEquals(1, mailbox.readUnread("agent_b").messages().size());
        }
    }
}
