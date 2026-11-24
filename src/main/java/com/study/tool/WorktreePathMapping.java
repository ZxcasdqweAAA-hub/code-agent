package com.study.tool;

import java.nio.file.Path;
import java.util.Objects;

/** Per-subagent mapping of inherited parent paths into its own worktree. */
public record WorktreePathMapping(Path parentRoot, Path worktreeRoot) {
    public WorktreePathMapping {
        Objects.requireNonNull(parentRoot, "parentRoot");
        Objects.requireNonNull(worktreeRoot, "worktreeRoot");
        if (!parentRoot.isAbsolute() || !worktreeRoot.isAbsolute()) {
            throw new IllegalArgumentException("worktree 映射根必须是绝对路径");
        }
        parentRoot = parentRoot.normalize();
        worktreeRoot = worktreeRoot.normalize();
        if (parentRoot.equals(worktreeRoot)) throw new IllegalArgumentException("父目录和 worktree 目录不能相同");
    }

    public Path resolve(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) return worktreeRoot;
        Path raw = Path.of(rawPath);
        if (!raw.isAbsolute()) return worktreeRoot.resolve(raw).normalize();
        Path normalized = raw.normalize();
        // Worktrees may be nested inside the parent workspace.
        if (normalized.startsWith(worktreeRoot)) return normalized;
        if (normalized.startsWith(parentRoot)) return worktreeRoot.resolve(parentRoot.relativize(normalized)).normalize();
        return normalized;
    }
}
