package com.study.team.filelock;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;

public final class FileLock {
    private static final Duration STALE_AFTER = Duration.ofSeconds(10);

    private FileLock() {
    }

    public static AutoCloseable acquire(Path lockPath) throws IOException {
        Files.createDirectories(lockPath.getParent());
        IOException last = null;
        for (int i = 0; i < 10; i++) {
            try {
                Files.writeString(lockPath, Thread.currentThread().getName(),
                        StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                return () -> Files.deleteIfExists(lockPath);
            } catch (IOException e) {
                last = e;
                clearStale(lockPath);
                sleepJitter();
            }
        }
        throw new IOException("获取文件锁失败: " + lockPath, last);
    }

    private static void clearStale(Path lockPath) {
        try {
            if (Files.exists(lockPath)
                    && Files.getLastModifiedTime(lockPath).toInstant().isBefore(Instant.now().minus(STALE_AFTER))) {
                Files.deleteIfExists(lockPath);
            }
        } catch (IOException ignored) {
            // Another writer may own or remove the lock.
        }
    }

    private static void sleepJitter() {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextInt(5, 101));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
