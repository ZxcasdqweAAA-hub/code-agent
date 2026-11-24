package com.study.session;
import com.study.conversation.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class TeamDeliveryTest {
    @TempDir Path session;
    @Test void storesBodyAndReceiptTogetherAndDeduplicatesAcrossSnapshot() throws Exception {
        var delivery = new TeamDelivery("team_a", "msg_a", "agent_a", Message.user("body with 中文 and \\\""));
        try (var writer = SessionWriter.create(session, "fake")) {
            writer.append(Message.user("start"));
            writer.appendTeamDelivery(delivery);
            writer.appendTeamDelivery(delivery);
        }
        var first = SessionLoader.inspectForResume(session);
        assertEquals(2, first.messages().size());
        assertEquals(delivery.message(), first.messages().getLast());
        assertEquals(java.util.Set.of(delivery.key()), first.deliveredTeamMessageIds());
        assertTrue(first.deliveredTaskIds().isEmpty());
        try (var writer = SessionWriter.openForResume(session, "fake")) {
            writer.replace(first.messages());
            writer.appendTeamDelivery(delivery);
        }
        var second = SessionLoader.inspectForResume(session);
        assertEquals(first.messages(), second.messages());
        assertEquals(first.deliveredTeamMessageIds(), second.deliveredTeamMessageIds());
    }
}
