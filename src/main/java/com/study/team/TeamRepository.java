package com.study.team;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Single-process owner of project team data. Never steals an OS lock by age. */
public final class TeamRepository implements AutoCloseable {
    private final Path projectRoot;
    private final Path root;
    private final FileChannel owner;
    private final FileLock ownerLock;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile boolean closed;
    private final Map<String, TeamSnapshot> snapshots = new LinkedHashMap<>();
    private final ObjectMapper json = new ObjectMapper();
    private final Faults faults;
    private final List<String> warnings = new ArrayList<>();
    private final Set<String> dirtyProjections = new HashSet<>();
    @FunctionalInterface public interface Faults { void check(String boundary) throws IOException; }

    public TeamRepository(Path projectRoot) throws IOException {
        this(projectRoot, boundary -> {});
    }

    public TeamRepository(Path projectRoot, Faults faults) throws IOException {
        this.faults = Objects.requireNonNull(faults);
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        Files.createDirectories(this.projectRoot);
        root = this.projectRoot.resolve(".code-agent/teams");
        rejectLinks(root);
        Files.createDirectories(root);
        rejectLinks(root.resolve(".owner.lock"));
        var channel = FileChannel.open(root.resolve(".owner.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock acquired;
        try {
            acquired = channel.tryLock();
            if (acquired == null) throw new IOException("Project team repository is already owned: " + root);
        } catch (IOException | OverlappingFileLockException e) {
            channel.close();
            throw new IOException("Cannot acquire project team owner lock: " + root, e);
        }
        owner = channel;
        ownerLock = acquired;
        try { load(); } catch (IOException | RuntimeException e) { close(); throw e; }
    }

    public Path projectRoot() { return projectRoot; }
    public Path root() { return root; }

    public List<TeamSnapshot> list() throws IOException {
        lock.lock();
        try { ensureOpen(); return List.copyOf(snapshots.values()); }
        finally { lock.unlock(); }
    }

    public TeamSnapshot read(String teamId) throws IOException {
        lock.lock();
        try {
            ensureOpen();
            var current = snapshots.get(teamId);
            if (current == null) throw new IOException("Team not found: " + teamId);
            if (dirtyProjections.contains(teamId)) projectBestEffort(current);
            return current;
        } finally { lock.unlock(); }
    }

    public TeamSnapshot create(TeamSnapshot initial) throws IOException {
        lock.lock();
        try {
            ensureOpen();
            String teamId = initial.team().teamId();
            Path dir = teamDir(teamId);
            if (snapshots.containsKey(teamId) || Files.exists(dir)) throw new IOException("Team ID already exists");
            if (initial.team().revision() != 0) throw new IOException("Initial revision must be zero");
            if (!initial.team().projectRoot().equals(projectRoot.toString())) throw new IOException("Team project mismatch");
            if (bindingForSession(initial.team().leadSessionId()).isPresent())
                throw new IOException("Session already has an active team");
            if (snapshots.values().stream().anyMatch(s -> s.team().teamName().equalsIgnoreCase(initial.team().teamName())))
                throw new IOException("Team name already exists");
            commit(initial.revision(1));
            return snapshots.get(teamId);
        } finally { lock.unlock(); }
    }

    public <T> T transact(String teamId, TeamMutation<T> mutation) throws IOException {
        lock.lock();
        try {
            var before = read(teamId);
            var change = mutation.apply(before);
            var next = change.snapshot();
            if (!next.team().teamId().equals(teamId) || next.team().revision() != before.team().revision())
                throw new IOException("Mutation identity/version mismatch");
            commit(next.revision(before.team().revision() + 1));
            return change.value();
        } finally { lock.unlock(); }
    }
    @FunctionalInterface public interface Reader<T> { T apply(TeamSnapshot snapshot) throws IOException; }
    public <T> T inspect(String teamId, Reader<T> reader) throws IOException {
        lock.lock();
        try { return reader.apply(read(teamId)); } finally { lock.unlock(); }
    }

    public List<String> warnings() {
        lock.lock();
        try { return List.copyOf(warnings); } finally { lock.unlock(); }
    }

    public Optional<TeamBinding> bindingForSession(String sessionId) throws IOException {
        lock.lock();
        try {
            ensureOpen();
            return snapshots.values().stream().filter(s -> s.team().status() == TeamStatus.OPEN)
                    .filter(s -> s.team().leadSessionId().equals(sessionId))
                    .map(s -> new TeamBinding(s.team().teamId(), s.team().leadId(), TeamRole.LEAD)).findFirst();
        } finally { lock.unlock(); }
    }

    public Optional<TeamBinding> memberBinding(String teamId, String agentId) throws IOException {
        var snapshot = read(teamId);
        if (snapshot.team().status() != TeamStatus.OPEN) return Optional.empty();
        return Optional.ofNullable(snapshot.members().get(agentId)).map(m -> new TeamBinding(teamId, agentId, m.role()));
    }

    private void commit(TeamSnapshot next) throws IOException {
        String teamId = next.team().teamId();
        Path dir = teamDir(teamId);
        // Validate every generated path before committing the transaction.
        for (var id : next.members().keySet()) memberDir(teamId, id);
        for (var id : next.tasks().keySet()) taskDir(teamId, id);
        var event = new TeamEvent(1, "event_" + UUID.randomUUID().toString().replace("-", ""),
                next.team().revision(), System.currentTimeMillis(), next);
        byte[] bytes = (json.writeValueAsString(event) + "\n").getBytes(StandardCharsets.UTF_8);
        faults.check("beforeCommit");
        Files.createDirectories(dir);
        try (var log = FileChannel.open(dir.resolve("events.jsonl"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
            faults.check("append");
            var buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) log.write(buffer);
            log.force(true);
        } catch (IOException e) {
            // A partial write is resolved only by replay under a fresh owner lock.
            close();
            throw new IOException("Transaction write failed; reopen repository to recover", e);
        }
        snapshots.put(teamId, next);
        projectBestEffort(next);
    }

    private void load() throws IOException {
        try (var dirs = Files.list(root)) {
            for (Path dir : dirs.filter(Files::isDirectory).sorted().toList()) {
                Path checked = teamDir(dir.getFileName().toString());
                Path log = checked.resolve("events.jsonl");
                if (!Files.exists(log)) continue; // Uncommitted directory/legacy data is retained.
                rejectLinks(log);
                replay(log, checked.getFileName().toString());
            }
        }
        for (var snapshot : snapshots.values()) projectBestEffort(snapshot);
    }

    private void replay(Path log, String teamId) throws IOException {
        byte[] bytes = Files.readAllBytes(log);
        int complete = bytes.length;
        while (complete > 0 && bytes[complete - 1] != '\n') complete--;
        if (complete != bytes.length) {
            Path backup = log.resolveSibling("events-tail-" + UUID.randomUUID() + ".bak");
            Persistence.writeBytes(backup, Arrays.copyOfRange(bytes, complete, bytes.length));
            try (var channel = FileChannel.open(log, StandardOpenOption.WRITE)) { channel.truncate(complete); channel.force(true); }
            warnings.add("Recovered incomplete event tail: " + backup);
        }
        long expected = 1;
        int start = 0;
        for (int i = 0; i < complete; i++) {
            if (bytes[i] != '\n') continue;
            TeamEvent event;
            try { event = json.readValue(Arrays.copyOfRange(bytes, start, i), TeamEvent.class); }
            catch (IOException | RuntimeException e) { throw new IOException("Corrupt team event at byte " + start + ": " + log, e); }
            if (event.schemaVersion() != 1 || event.revision() != expected || event.snapshot() == null
                    || event.snapshot().team().revision() != expected || !event.snapshot().team().teamId().equals(teamId))
                throw new IOException("Invalid team event sequence: " + log);
            snapshots.put(teamId, event.snapshot());
            expected++;
            start = i + 1;
        }
    }

    private void projectBestEffort(TeamSnapshot snapshot) {
        dirtyProjections.add(snapshot.team().teamId());
        try {
            faults.check("projection");
            Path dir = teamDir(snapshot.team().teamId());
            Persistence.writeJson(dir.resolve("team.json"), snapshot.team());
            for (var member : snapshot.members().values()) {
                var projection = json.valueToTree(member);
                ((com.fasterxml.jackson.databind.node.ObjectNode) projection).put("revision", snapshot.team().revision());
                Persistence.writeJson(memberDir(snapshot.team().teamId(), member.agentId()).resolve("agent.json"), projection);
            }
            for (var task : snapshot.tasks().values()) {
                var projection = (com.fasterxml.jackson.databind.node.ObjectNode) json.valueToTree(task);
                projection.put("revision", snapshot.team().revision());
                projection.put("executionStatus", task.executionStatus().name());
                projection.put("reviewStatus", task.reviewStatus().name());
                Persistence.writeJson(taskDir(snapshot.team().teamId(), task.id()).resolve("task.json"), projection);
            }
            var bindings = new LinkedHashMap<String, TeamBinding>();
            for (var current : snapshots.values()) if (current.team().status() == TeamStatus.OPEN) {
                var previous = bindings.put(current.team().leadSessionId(), new TeamBinding(current.team().teamId(),
                        current.team().leadId(), TeamRole.LEAD));
                if (previous != null) throw new IOException("Duplicate active session binding");
            }
            rejectLinks(root.resolve("bindings.json"));
            Persistence.writeJson(root.resolve("bindings.json"), bindings);
            dirtyProjections.remove(snapshot.team().teamId());
        } catch (IOException e) {
            if (warnings.size() < 100) warnings.add("Committed state needs projection repair: " + e.getMessage());
        }
    }

    public Path teamDir(String teamId) throws IOException { return child(root, teamId); }
    public Path memberDir(String teamId, String agentId) throws IOException {
        return child(teamDir(teamId).resolve("agents"), agentId);
    }
    public Path taskDir(String teamId, String taskId) throws IOException {
        return child(teamDir(teamId).resolve("tasks"), taskId);
    }

    private Path child(Path parent, String id) throws IOException {
        ensureOpen();
        if (id == null || !id.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))
            throw new IOException("Invalid internal ID");
        Path path = parent.resolve(id).toAbsolutePath().normalize();
        if (!path.startsWith(root) || !path.startsWith(parent.toAbsolutePath().normalize()))
            throw new IOException("Path outside team repository");
        rejectLinks(path);
        return path;
    }

    private void rejectLinks(Path path) throws IOException {
        Path current = projectRoot;
        // The project path is explicitly selected; generated descendants may not redirect it.
        for (Path part : projectRoot.relativize(path)) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) throw new IOException("Team data path is a symbolic link: " + current);
        }
    }

    private void ensureOpen() throws IOException { if (closed) throw new IOException("Team repository is closed"); }

    @Override public void close() throws IOException {
        lock.lock();
        try {
            if (closed) return;
            closed = true;
            try { ownerLock.release(); } finally { owner.close(); }
        } finally { lock.unlock(); }
    }
}
