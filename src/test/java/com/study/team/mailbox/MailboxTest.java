package com.study.team.mailbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MailboxTest {
    @TempDir
    Path temp;

    @Test
    void readingRetainsMessageUntilDurableConsumerAcknowledgesIt() throws Exception {
        Mailbox mailbox = new Mailbox(temp);
        mailbox.write("lead", "alice", MessageType.TEXT, "hello", "body", Map.of());

        ReadUnreadResult first = mailbox.readUnread("alice");
        assertEquals(1, first.messages().size());
        assertEquals("body", first.messages().getFirst().content());

        assertEquals(first, mailbox.readUnread("alice"));
        mailbox.acknowledge("alice", first.messages().getFirst().id());
        assertTrue(mailbox.readUnread("alice").messages().isEmpty());
    }

    @Test void stableIdsAreIdempotentAndSequencesSurviveDeletion() throws Exception {
        var mailbox = new Mailbox(temp);
        var first = mailbox.enqueue("msg_a", "lead", "alice", MessageType.TEXT, "", "body", Map.of(), "task_a");
        assertEquals(first, mailbox.enqueue("msg_a", "lead", "alice", MessageType.TEXT, "", "body", Map.of(), "task_a"));
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> mailbox.enqueue(
                "msg_a", "lead", "alice", MessageType.TEXT, "", "different", Map.of(), "task_a"));
        mailbox.acknowledge("alice", first.id());
        var second = new Mailbox(temp).write("lead", "alice", MessageType.TEXT, "", "next", Map.of());
        assertTrue(second.sequence() > first.sequence());
    }
}
