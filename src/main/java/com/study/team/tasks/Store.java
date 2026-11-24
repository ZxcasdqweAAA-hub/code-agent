package com.study.team.tasks;

import com.study.team.Persistence;
import com.study.team.filelock.FileLock;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

public final class Store {
    private final Path file;

    public Store(Path file) {
        this.file = file;
    }

    public Task create(String title, String description, String assignee, List<String> blockedBy) throws IOException {
        try (AutoCloseable ignored = FileLock.acquire(lock())) {
            Box box = read();
            String id = nextId();
            Task task = new Task(id, title, description, assignee, Status.PENDING,
                    blockedBy == null ? List.of() : blockedBy, List.of(), System.currentTimeMillis(), System.currentTimeMillis());
            List<Task> tasks = new ArrayList<>(box.tasks());
            tasks.add(task);
            Box updated = normalizeLinks(new Box(tasks));
            Persistence.writeJson(file, updated);
            return updated.tasks().stream().filter(item -> item.id().equals(id)).findFirst().orElse(task);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("创建任务失败: " + e.getMessage(), e);
        }
    }

    public Optional<TaskView> get(String id) throws IOException {
        return list("").stream().filter(view -> view.task().id().equals(id)).findFirst();
    }

    public List<TaskView> list(String status) throws IOException {
        Box box = readUnlocked();
        String normalized = status == null ? "" : status.trim().toUpperCase();
        return box.tasks().stream()
                .filter(task -> normalized.isBlank() || task.status().name().equals(normalized))
                .map(task -> new TaskView(task, isReady(task, box.tasks())))
                .toList();
    }

    public Task update(String id, String title, String description, String assignee, String status,
                       List<String> addBlockedBy, List<String> addBlocks) throws IOException {
        try (AutoCloseable ignored = FileLock.acquire(lock())) {
            Box box = read();
            List<Task> next = new ArrayList<>();
            Task updated = null;
            for (Task task : box.tasks()) {
                if (!task.id().equals(id)) {
                    next.add(task);
                    continue;
                }
                Status nextStatus = status == null || status.isBlank()
                        ? task.status()
                        : Status.valueOf(status.trim().toUpperCase());
                List<String> blockedBy = merge(task.blockedBy(), addBlockedBy);
                List<String> blocks = merge(task.blocks(), addBlocks);
                updated = new Task(
                        task.id(),
                        title == null || title.isBlank() ? task.title() : title,
                        description == null ? task.description() : description,
                        assignee == null ? task.assignee() : assignee,
                        nextStatus,
                        blockedBy,
                        blocks,
                        task.createdAt(),
                        System.currentTimeMillis());
                next.add(updated);
            }
            if (updated == null) {
                throw new IOException("任务不存在: " + id);
            }
            Box saved = normalizeLinks(new Box(next));
            Persistence.writeJson(file, saved);
            return saved.tasks().stream().filter(task -> task.id().equals(id)).findFirst().orElse(updated);
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("更新任务失败: " + e.getMessage(), e);
        }
    }

    private Box readUnlocked() throws IOException {
        try (AutoCloseable ignored = FileLock.acquire(lock())) {
            return read();
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("读取任务失败: " + e.getMessage(), e);
        }
    }

    private Box read() throws IOException {
        return Persistence.readJson(file, Box.class, new Box(List.of()));
    }

    private Box normalizeLinks(Box box) {
        List<Task> original = box.tasks();
        List<Task> normalized = new ArrayList<>();
        for (Task task : original) {
            LinkedHashSet<String> blockedBy = new LinkedHashSet<>(task.blockedBy());
            LinkedHashSet<String> blocks = new LinkedHashSet<>(task.blocks());
            for (Task other : original) {
                if (other.blockedBy().contains(task.id())) {
                    blocks.add(other.id());
                }
                if (other.blocks().contains(task.id())) {
                    blockedBy.add(other.id());
                }
            }
            normalized.add(new Task(task.id(), task.title(), task.description(), task.assignee(),
                    task.status(), List.copyOf(blockedBy), List.copyOf(blocks), task.createdAt(), task.updatedAt()));
        }
        return new Box(normalized);
    }

    private boolean isReady(Task task, List<Task> all) {
        if (task.status() == Status.COMPLETED) {
            return false;
        }
        for (String blocker : task.blockedBy()) {
            Optional<Task> found = all.stream().filter(item -> item.id().equals(blocker)).findFirst();
            if (found.isPresent() && found.get().status() != Status.COMPLETED) {
                return false;
            }
        }
        return true;
    }

    private List<String> merge(List<String> current, List<String> additions) {
        LinkedHashSet<String> set = new LinkedHashSet<>(current == null ? List.of() : current);
        if (additions != null) {
            additions.stream().filter(value -> value != null && !value.isBlank()).forEach(set::add);
        }
        return List.copyOf(set);
    }

    private Path lock() {
        return file.resolveSibling(file.getFileName() + ".lock");
    }

    private String nextId() {
        return "task_%06x".formatted(ThreadLocalRandom.current().nextInt(0x1000000));
    }

    public record TaskView(Task task, boolean isReady) {
    }

    public record Box(List<Task> tasks) {
        public Box {
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
        }
    }
}
