package com.study.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.study.conversation.ConversationManager;
import com.study.conversation.ConversationPersistenceException;
import com.study.conversation.Message;
import com.study.session.SessionLoader;
import com.study.session.SessionRecovery;
import com.study.session.SessionWriter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Disk records only. Scanning never starts a task or contacts a model. */
public final class BackgroundAgentStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path parent;

    public BackgroundAgentStore(Path parentSessionDir) {
        parent = parentSessionDir.toAbsolutePath().normalize();
    }

    public StoredBackgroundAgent create(BackgroundAgentMetadata metadata, List<Message> initialMessages) throws IOException {
        validate(metadata);
        Path root = parent.resolve("subagents");
        Files.createDirectories(root);
        checkRoot(root);
        Path dir = root.resolve(metadata.agentId());
        Files.createDirectory(dir);
        SessionWriter writer = null;
        try {
            writer = SessionWriter.create(dir, metadata.model());
            for (Message message : initialMessages) writer.append(message);
            writer.appendTaskState(new BackgroundAgentState("RUNNING", "", "", null, System.currentTimeMillis()));
            Path temporary = dir.resolve("metadata.json.tmp");
            Files.writeString(temporary, JSON.writeValueAsString(metadata), StandardOpenOption.CREATE_NEW);
            Files.move(temporary, dir.resolve("metadata.json"), StandardCopyOption.ATOMIC_MOVE);
            return bind(new BackgroundAgentRecord(dir, metadata, null), writer);
        } catch (Exception e) {
            if (writer != null) try { writer.close(); } catch (IOException close) { e.addSuppressed(close); }
            if (e instanceof IOException io) throw io;
            throw new IOException("保存后台初始会话失败", e);
        }
    }

    public List<BackgroundAgentRecord> inspect(Path parentSessionDir) throws IOException {
        if (!parent.equals(parentSessionDir.toAbsolutePath().normalize())) throw new IOException("后台会话所属主会话不匹配");
        Path root = parent.resolve("subagents");
        if (!Files.exists(root)) return List.of();
        checkRoot(root);
        List<BackgroundAgentRecord> records = new ArrayList<>();
        try (var entries = Files.list(root)) {
            for (Path dir : entries.sorted().toList()) {
                if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    checkDirectory(dir);
                    var metadata = JSON.readValue(Files.readString(dir.resolve("metadata.json")), BackgroundAgentMetadata.class);
                    validate(metadata);
                    if (!dir.getFileName().toString().equals(metadata.agentId())) throw new IOException("任务目录与身份不匹配");
                    records.add(new BackgroundAgentRecord(dir, metadata, null));
                } catch (Exception e) {
                    records.add(new BackgroundAgentRecord(dir, null, "后台记录不可恢复: " + dir.getFileName()
                            + "（" + e.getClass().getSimpleName() + "）"));
                }
            }
        }
        return List.copyOf(records);
    }

    public StoredBackgroundAgent open(BackgroundAgentRecord record) throws IOException {
        checkDirectory(record.directory());
        validate(record.metadata());
        var writer = SessionWriter.openForResume(record.directory(), record.metadata().model());
        try { return bind(record, writer); }
        catch (Exception e) {
            try { writer.close(); } catch (IOException close) { e.addSuppressed(close); }
            if (e instanceof IOException io) throw io;
            throw new IOException("加载后台会话失败", e);
        }
    }

    private StoredBackgroundAgent bind(BackgroundAgentRecord record, SessionWriter writer) throws IOException {
        SessionRecovery loaded = SessionLoader.inspectForResume(record.directory());
        for (Message repair : loaded.repairs()) writer.append(repair);
        var conversation = new ConversationManager(message -> io(() -> writer.append(message)),
                messages -> io(() -> writer.replace(messages)), truncation -> io(() -> writer.truncate(truncation)));
        conversation.copyFrom(loaded.messages());
        return new StoredBackgroundAgent(record, writer, conversation, loaded.taskState());
    }

    public void deleteDelivered(BackgroundAgentRecord record) throws IOException {
        Path dir = record.directory().toAbsolutePath().normalize();
        if (!Files.exists(dir)) return;
        checkDirectory(dir);
        // Do not follow links; never clean the workspace through the metadata path.
        try (var files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }

    private void checkRoot(Path root) throws IOException {
        if (!root.toRealPath().getParent().equals(parent.toRealPath()) || Files.isSymbolicLink(root)) {
            throw new IOException("后台记录目录超出所属会话");
        }
    }

    private void checkDirectory(Path dir) throws IOException {
        Path root = parent.resolve("subagents");
        checkRoot(root);
        if (!root.equals(dir.toAbsolutePath().normalize().getParent()) || Files.isSymbolicLink(dir)
                || !dir.toRealPath().getParent().equals(root.toRealPath())) {
            throw new IOException("后台记录目录超出所属会话");
        }
        for (String name : List.of("metadata.json", "conversation.jsonl", "conversation.lock")) {
            Path file = dir.resolve(name);
            if (Files.isSymbolicLink(file) || (Files.exists(file)
                    && !file.toRealPath().getParent().equals(dir.toRealPath()))) {
                throw new IOException("后台记录文件超出任务目录");
            }
        }
    }

    private void validate(BackgroundAgentMetadata metadata) throws IOException {
        if (metadata == null || (metadata.schemaVersion() != 1 && metadata.schemaVersion() != 2) || !metadata.background()
                || metadata.agentId() == null || !metadata.agentId().matches("[a-zA-Z0-9_-]+")
                || !parent.getFileName().toString().equals(metadata.parentSessionId())
                || metadata.parentToolCallId() == null || metadata.parentToolCallId().isBlank()
                || metadata.mode() == null || metadata.workspace() == null || metadata.model() == null
                || metadata.model().isBlank() || !Path.of(metadata.workspace()).isAbsolute()
                || metadata.name() == null || metadata.subagentType() == null
                || metadata.task() == null || metadata.systemPrompt() == null) {
            throw new IOException("后台元数据不完整或不兼容");
        }
        boolean worktree = metadata.worktreeName() != null && !metadata.worktreeName().isBlank();
        if (metadata.schemaVersion() == 2 && worktree) {
            try {
                new com.study.tool.WorktreePathMapping(Path.of(metadata.parentWorkspace()), Path.of(metadata.workspace()));
            } catch (RuntimeException e) { throw new IOException("后台 worktree 缺少合法的父目录映射配置", e); }
        } else if (metadata.parentWorkspace() != null && !metadata.parentWorkspace().isBlank()) {
            throw new IOException("非 v2 worktree 后台任务不能启用父目录映射");
        }
    }

    private static void io(IoAction action) {
        try { action.run(); }
        catch (IOException e) { throw new ConversationPersistenceException("后台会话保存失败", e); }
    }

    @FunctionalInterface private interface IoAction { void run() throws IOException; }

    public record BackgroundAgentRecord(Path directory, BackgroundAgentMetadata metadata, String error) {}

    public static final class StoredBackgroundAgent implements AutoCloseable {
        private final BackgroundAgentRecord record;
        private final SessionWriter writer;
        private final ConversationManager conversation;
        private volatile BackgroundAgentState state;

        private StoredBackgroundAgent(BackgroundAgentRecord record, SessionWriter writer,
                                      ConversationManager conversation, BackgroundAgentState state) {
            this.record = record;
            this.writer = writer;
            this.conversation = conversation;
            this.state = state;
        }

        public BackgroundAgentRecord record() { return record; }
        public ConversationManager conversation() { return conversation; }
        public BackgroundAgentState state() { return state; }
        public synchronized void saveState(BackgroundAgentState next) throws IOException {
            if (state != null && state.terminal()) return;
            writer.appendTaskState(next);
            state = next;
        }
        @Override public void close() throws IOException { writer.close(); }
    }
}
