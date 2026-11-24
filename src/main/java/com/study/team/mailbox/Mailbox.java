package com.study.team.mailbox;

import com.study.team.Persistence;
import com.study.team.TeamRepository;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Pending copies only. Reading never acknowledges delivery to a session. */
public final class Mailbox {
    private static final ConcurrentHashMap<Path, Object> LOCKS = new ConcurrentHashMap<>();
    private final Path dir;
    private final String teamId;
    @FunctionalInterface public interface Faults { void check(String boundary) throws IOException; }
    private Faults faults = boundary -> {};
    public Mailbox(Path dir) { this(dir, ""); }
    public Mailbox(TeamRepository repository, String teamId) throws IOException {
        this(repository.teamDir(teamId).resolve("agents"), teamId);
    }
    public Mailbox(TeamRepository repository, String teamId, Faults faults) throws IOException {
        this(repository, teamId); this.faults = Objects.requireNonNull(faults);
    }
    private Mailbox(Path dir, String teamId) { this.dir = dir.toAbsolutePath().normalize(); this.teamId = teamId; }
    public Path dir() { return dir; }
    public Message write(String from, String to, MessageType type, String summary,
                         String content, Map<String, Object> payload) throws IOException {
        return enqueue("msg_" + UUID.randomUUID().toString().replace("-", ""), from, to, type, summary, content, payload, "");
    }
    public Message enqueue(String id, String from, String to, MessageType type, String summary,
                           String content, Map<String, Object> payload, String taskId) throws IOException {
        Path inbox = inbox(to);
        synchronized (LOCKS.computeIfAbsent(inbox, ignored -> new Object())) {
            Path file = messageFile(to, id);
            var existing = Persistence.readJson(file, Message.class, null);
            if (existing != null) {
                if (!existing.from().equals(from) || !existing.to().equals(to) || !existing.content().equals(content)
                        || existing.type() != type || !existing.taskId().equals(taskId == null ? "" : taskId))
                    throw new IOException("Message ID already has different contents");
                return existing;
            }
            Path sequenceFile = inbox.getParent().resolve("sequence.json");
            var previous = Persistence.readJson(sequenceFile, Sequence.class, new Sequence(0));
            long sequence = Math.addExact(previous.value(), 1);
            Persistence.writeJson(sequenceFile, new Sequence(sequence));
            var message = new Message(id, from, to, type, summary, content, payload, System.currentTimeMillis(),
                    false, 1, teamId, taskId, sequence);
            faults.check("beforeInbox");
            Persistence.writeJson(file, message);
            faults.check("afterInbox");
            return message;
        }
    }
    public ReadUnreadResult readUnread(String agentId) throws IOException {
        Path inbox = inbox(agentId);
        synchronized (LOCKS.computeIfAbsent(inbox, ignored -> new Object())) {
            if (!Files.isDirectory(inbox)) return new ReadUnreadResult(List.of());
            List<Message> messages = new ArrayList<>();
            try (var files = Files.list(inbox)) {
                for (var file : files.filter(p -> p.getFileName().toString().endsWith(".json")).toList()) {
                    checkLinks(file);
                    var message = Persistence.readJson(file, Message.class, null);
                    if (message == null || !message.to().equals(agentId) || !message.teamId().equals(teamId)
                            || !messageFile(agentId, message.id()).equals(file)) throw new IOException("Invalid inbox message: " + file);
                    messages.add(message);
                }
            }
            messages.sort(Comparator.comparingLong(Message::sequence).thenComparing(Message::id));
            return new ReadUnreadResult(List.copyOf(messages));
        }
    }
    public void acknowledge(String agentId, String messageId) throws IOException {
        Path inbox = inbox(agentId);
        synchronized (LOCKS.computeIfAbsent(inbox, ignored -> new Object())) {
            faults.check("beforeAck");
            Files.deleteIfExists(messageFile(agentId, messageId));
            faults.check("afterAck");
        }
    }
    private Path inbox(String agentId) throws IOException {
        validateId(agentId);
        Path path = dir.resolve(agentId).resolve("inbox"); checkLinks(path); return path;
    }
    private Path messageFile(String agentId, String messageId) throws IOException {
        validateId(messageId);
        Path file = inbox(agentId).resolve(messageId + ".json"); checkLinks(file); return file;
    }
    private void validateId(String id) throws IOException {
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) throw new IOException("Invalid mailbox ID");
    }
    private void checkLinks(Path path) throws IOException {
        for (Path current = path; current != null && current.startsWith(dir); current = current.getParent())
            if (Files.isSymbolicLink(current)) throw new IOException("Mailbox path is a symbolic link");
    }
    public record Sequence(long value) {}
}
