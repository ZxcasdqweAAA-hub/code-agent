package com.study.session;

import com.study.compact.SessionContext;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.stream.Stream;

public final class SessionCleaner {
    private SessionCleaner() {
    }

    public static void cleanExpired(Path sessionsDir, Duration maxAge) {
        if (sessionsDir == null || maxAge == null || Files.notExists(sessionsDir)) {
            return;
        }
        try (Stream<Path> stream = Files.list(sessionsDir)) {
            stream.filter(Files::isDirectory).forEach(dir -> cleanOne(dir, maxAge));
        } catch (IOException ignored) {
            // Cleanup is best-effort.
        }
    }

    private static void cleanOne(Path dir, Duration maxAge) {
        try {
            Instant created = SessionContext.parseSessionTime(dir.getFileName().toString())
                    .atZone(ZoneId.systemDefault())
                    .toInstant();
            if (Duration.between(created, Instant.now()).compareTo(maxAge) <= 0) {
                return;
            }
            try (Stream<Path> walk = Files.walk(dir)) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        } catch (Exception ignored) {
            // Skip invalid or undeletable sessions.
        }
    }
}
