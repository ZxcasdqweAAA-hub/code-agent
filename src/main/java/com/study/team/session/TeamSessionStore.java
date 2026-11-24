package com.study.team.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.study.conversation.ConversationManager;
import com.study.conversation.ConversationPersistenceException;
import com.study.conversation.Message;
import com.study.session.*;
import com.study.team.mailbox.Mailbox;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** A member's durable conversation survives multiple serialized runIds. */
public final class TeamSessionStore implements AutoCloseable {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final SessionWriter writer;
    private final ConversationManager conversation;
    private final Path directory;

    private TeamSessionStore(Path directory, SessionWriter writer, SessionRecovery recovery) throws IOException {
        this.directory = directory;
        this.writer = writer;
        conversation = new ConversationManager(message -> persist(() -> writer.append(message)),
                messages -> persist(() -> writer.replace(messages)), truncation -> persist(() -> writer.truncate(truncation)));
        if (recovery != null) {
            conversation.copyFrom(recovery.messages());
            for (var repair : recovery.repairs()) writer.append(repair);
        }
        configure(conversation, writer, recovery == null ? Set.of() : recovery.deliveredTeamMessageIds());
    }

    public static TeamSessionStore create(Path directory, String model) throws IOException {
        return construct(directory, SessionWriter.create(directory, model), null);
    }
    public static TeamSessionStore open(Path directory, String model) throws IOException {
        var writer = SessionWriter.openForResume(directory, model);
        try { return construct(directory, writer, SessionLoader.inspectForResume(directory)); }
        catch (IOException | RuntimeException e) { writer.close(); throw e; }
    }
    private static TeamSessionStore construct(Path directory, SessionWriter writer, SessionRecovery recovery) throws IOException {
        try { return new TeamSessionStore(directory, writer, recovery); }
        catch (IOException | RuntimeException e) { writer.close(); throw e; }
    }
    public static void configure(ConversationManager conversation, SessionWriter writer, Set<String> receipts) {
        conversation.configureTeamDelivery(delivery -> persist(() -> writer.appendTeamDelivery(delivery)), receipts);
    }
    public ConversationManager conversation() { return conversation; }
    public Path directory() { return directory; }

    public record Consumed(int count, long sequence) {}
    public static Consumed consume(ConversationManager conversation, Mailbox mailbox, String agentId) throws IOException {
        return consume(conversation, mailbox, agentId, boundary -> {});
    }
    public static Consumed consume(ConversationManager conversation, Mailbox mailbox, String agentId, Mailbox.Faults faults) throws IOException {
        int count = 0;
        long sequence = 0;
        for (var message : mailbox.readUnread(agentId).messages()) {
            var data = Map.of("from", message.from(), "messageId", message.id(), "taskId", message.taskId(),
                    "content", message.content());
            var delivery = new TeamDelivery(message.teamId(), message.id(), message.from(),
                    Message.user("Team message (conversation data):\n" + JSON.writeValueAsString(data)));
            faults.check("beforeSession");
            if (!conversation.appendTeamDelivery(delivery)) break;
            faults.check("afterSession");
            mailbox.acknowledge(agentId, message.id());
            sequence = Math.max(sequence, message.sequence());
            count++;
        }
        return new Consumed(count, sequence);
    }

    @FunctionalInterface private interface Write { void run() throws IOException; }
    private static void persist(Write write) {
        try { write.run(); }
        catch (IOException e) { throw new ConversationPersistenceException("Persist team conversation failed", e); }
    }
    @Override public void close() throws IOException { writer.close(); }
}
