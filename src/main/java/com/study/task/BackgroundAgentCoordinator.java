package com.study.task;

import com.study.agent.Agent;
import com.study.agent.TurnStatus;
import com.study.compact.SessionContext;
import com.study.conversation.ConversationManager;
import com.study.conversation.ConversationPersistenceException;
import com.study.conversation.Message;
import com.study.hook.HookRuntime;
import com.study.permission.Mode;
import com.study.session.BackgroundDelivery;
import com.study.worktree.WorktreeManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Coordinates disk facts and the in-process task manager; no global active-session pointer. */
public final class BackgroundAgentCoordinator {
    private final Manager manager;
    private final WorktreeManager worktrees;

    public BackgroundAgentCoordinator(Manager manager, WorktreeManager worktrees) {
        this.manager = manager;
        this.worktrees = worktrees;
    }

    public record BackgroundLaunch(SessionContext session, String parentToolCallId, Agent parent,
            String name, String task, boolean fork, Path workspace, String worktreeName,
            String subagentType, String systemPrompt, List<String> allowedTools, Mode mode,
            int maxTurns, boolean dontAsk, List<Message> initialMessages) {}

    public record BackgroundSessionBinding(SessionContext session, ConversationManager conversation,
            Agent parent, Consumer<String> errors) {}

    public synchronized String launch(BackgroundLaunch launch) throws IOException {
        if (launch.session() == null || launch.parentToolCallId() == null || launch.parentToolCallId().isBlank()) {
            throw new IOException("后台启动需要可持久化的父会话和工具调用标识");
        }
        String id = manager.nextTaskId();
        boolean worktree = launch.worktreeName() != null && !launch.worktreeName().isBlank();
        var metadata = new BackgroundAgentMetadata(2, id, launch.session().sessionId(), launch.parentToolCallId(),
                launch.name(), launch.task(), launch.fork(), true, launch.workspace().toAbsolutePath().normalize().toString(),
                launch.worktreeName(), launch.subagentType(), launch.systemPrompt(), launch.allowedTools(),
                launch.mode(), launch.maxTurns(), launch.dontAsk(), launch.parent().client().model(), System.currentTimeMillis(),
                worktree ? launch.parent().workspace().toString() : null);
        var store = new BackgroundAgentStore(launch.session().sessionDir());
        var stored = store.create(metadata, launch.initialMessages());
        try { start(launch.parent(), stored, false); }
        catch (Exception e) {
            stored.close();
            throw new IOException("后台启动失败，任务记录已保留: " + id, e);
        }
        return id;
    }

    private void start(Agent parent, BackgroundAgentStore.StoredBackgroundAgent stored, boolean resumed) throws IOException {
        var metadata = stored.record().metadata();
        if (stored.state() != null && stored.state().terminal()) {
            manager.launchPersistent(null, stored, null);
            return;
        }
        Path directory = Path.of(metadata.workspace());
        if (!Files.isDirectory(directory)) throw new IOException("原工作目录不存在: " + directory);
        if (!parent.client().model().equals(metadata.model())) throw new IOException("当前模型与后台任务保存模型不一致");
        if (metadata.worktreeName() != null && !metadata.worktreeName().isBlank()) {
            if (metadata.parentWorkspace() == null || metadata.parentWorkspace().isBlank()) {
                throw new IOException("旧后台 worktree 任务缺少父目录映射配置，已保留记录，无法自动续跑");
            }
            if (worktrees == null || worktrees.get(metadata.worktreeName()).isEmpty()
                    || !worktrees.get(metadata.worktreeName()).orElseThrow().path().toAbsolutePath().normalize().equals(directory)) {
                throw new IOException("原 worktree 无法恢复");
            }
        }
        if (resumed) stored.saveState(new BackgroundAgentState("INTERRUPTED", "", "", null, System.currentTimeMillis()));
        stored.saveState(new BackgroundAgentState("RUNNING", "", "", null, System.currentTimeMillis()));
        Agent child = new Agent(parent.client(), parent.registry(), parent.version(), parent.permissions(), null,
                metadata.systemPrompt(), null, null, metadata.allowedTools(), parent.hookEngine(), new HookRuntime(),
                metadata.maxTurns(), metadata.dontAsk(), true, metadata.subagentType(), directory, metadata.parentSessionId());
        if (metadata.worktreeName() != null && !metadata.worktreeName().isBlank()) {
            child.configureWorktreePathMapping(Path.of(metadata.parentWorkspace()));
        }
        child.setRunMode(metadata.mode());
        child.setApprovalHandler((request, cancel) -> manager.awaitApproval(metadata.agentId(), request, cancel));
        child.setTerminalRecorder(finished -> {
            if (manager.isClosing()) {
                try { stored.saveState(new BackgroundAgentState("INTERRUPTED", "", "", null, System.currentTimeMillis())); }
                catch (IOException e) { throw new ConversationPersistenceException("保存中断状态失败", e); }
                return;
            }
            String status = finished.status() == TurnStatus.SUCCEEDED ? "COMPLETED"
                    : finished.status() == TurnStatus.CANCELLED ? "CANCELLED" : "FAILED";
            String report = stored.conversation().getMessages().stream()
                    .filter(message -> "assistant".equals(message.role()) && message.toolCalls().isEmpty())
                    .reduce((first, last) -> last).map(Message::content).orElse("");
            try {
                stored.saveState(new BackgroundAgentState(status, report, finished.reason(),
                        UUID.randomUUID().toString(), System.currentTimeMillis()));
            } catch (IOException e) { throw new ConversationPersistenceException("后台终态保存失败", e); }
        });
        manager.launchPersistent(child, stored, null);
    }

    public synchronized void restoreForSession(BackgroundSessionBinding binding) {
        var store = new BackgroundAgentStore(binding.session().sessionDir());
        try {
            for (var record : store.inspect(binding.session().sessionDir())) {
                if (record.error() != null) { binding.errors().accept(record.error()); continue; }
                if (manager.get(record.metadata().agentId()).isPresent()) continue;
                BackgroundAgentStore.StoredBackgroundAgent stored = null;
                try {
                    stored = store.open(record);
                    var state = stored.state();
                    if (state != null && state.terminal()
                            && binding.conversation().hasDelivery(record.metadata().agentId() + ":" + state.terminalId())) {
                        stored.close();
                        cleanupWorktree(record.metadata());
                        store.deleteDelivered(record);
                    } else start(binding.parent(), stored, true);
                } catch (Exception e) {
                    if (stored != null) try { stored.close(); } catch (IOException ignored) {}
                    binding.errors().accept("恢复后台任务 " + record.metadata().agentId() + " 失败: " + e.getMessage());
                }
            }
        } catch (IOException e) { binding.errors().accept("扫描后台任务失败: " + e.getMessage()); }
        drainDeliveries(binding);
    }

    public synchronized Map<String, String> associations(SessionContext session, Consumer<String> errors) {
        Map<String, String> associations = new LinkedHashMap<>();
        try {
            for (var record : new BackgroundAgentStore(session.sessionDir()).inspect(session.sessionDir())) {
                if (record.error() != null) { errors.accept(record.error()); continue; }
                BackgroundAgentState state = null;
                try {
                    state = com.study.session.SessionLoader.inspectForResume(record.directory()).taskState();
                } catch (IOException e) {
                    errors.accept("读取后台任务状态失败 " + record.metadata().agentId() + ": " + e.getMessage());
                }
                associations.put(record.metadata().parentToolCallId(), "已保存关联后台任务 agentId="
                        + record.metadata().agentId() + "；最后保存状态=" + (state == null ? "UNKNOWN" : state.status())
                        + "；正在检查恢复状态，请勿重复创建该任务。");
            }
        } catch (IOException e) { errors.accept("读取后台关联失败: " + e.getMessage()); }
        return Map.copyOf(associations);
    }

    public synchronized void drainDeliveries(BackgroundSessionBinding binding) {
        if (!binding.conversation().isToolBatchClosed()) return;
        for (var task : manager.list()) {
            if (!task.persistent() || !task.finished() || task.delivered()) continue;
            var stored = task.stored();
            var metadata = stored.record().metadata();
            if (!metadata.parentSessionId().equals(binding.session().sessionId())
                    || !stored.record().directory().getParent().getParent().equals(binding.session().sessionDir().toAbsolutePath().normalize())) continue;
            var state = stored.state();
            if (state == null || !state.terminal()) continue;
            String text = "<task-notification>\nTask " + metadata.agentId() + " (" + metadata.name() + "): "
                    + state.status() + "\nResult: " + state.result() + "\nError: " + state.error();
            if (metadata.worktreeName() != null && !metadata.worktreeName().isBlank()) {
                text += "\nWorktree: " + metadata.workspace() + "（有改动时保留）";
            }
            var delivery = new BackgroundDelivery(metadata.agentId(), state.terminalId(), Message.user(text + "\n</task-notification>"));
            try {
                if (!binding.conversation().appendDelivery(delivery)) continue;
                stored.close();
                cleanupWorktree(metadata);
                new BackgroundAgentStore(binding.session().sessionDir()).deleteDelivered(stored.record());
                task.markDelivered();
            } catch (Exception e) {
                binding.errors().accept("后台报告交付或清理失败 " + metadata.agentId() + ": " + e.getMessage());
            }
        }
    }

    private void cleanupWorktree(BackgroundAgentMetadata metadata) throws IOException {
        if (metadata.worktreeName() != null && !metadata.worktreeName().isBlank()) {
            if (worktrees == null) throw new IOException("worktree 管理器不可用，保留记录待清理");
            var original = worktrees.get(metadata.worktreeName());
            if (original.isPresent() && !original.get().path().toAbsolutePath().normalize().equals(Path.of(metadata.workspace()))) {
                throw new IOException("worktree 身份或路径不匹配，保留记录");
            }
            worktrees.autoCleanup(metadata.worktreeName());
        }
    }

    /** Conservative guard for existing age-based sweepers: saved tasks must survive until delivery. */
    public static boolean hasSavedTasks(Path workspace) {
        Path sessions = workspace.resolve(".code-agent/sessions");
        if (!Files.isDirectory(sessions)) return false;
        try (var directories = Files.list(sessions)) {
            for (Path directory : directories.toList()) {
                Path children = directory.resolve("subagents");
                if (Files.isDirectory(children)) try (var tasks = Files.list(children)) {
                    if (tasks.findAny().isPresent()) return true;
                }
            }
        } catch (IOException e) { return true; }
        return false;
    }
}
