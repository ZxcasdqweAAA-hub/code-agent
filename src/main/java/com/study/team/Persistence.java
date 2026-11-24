package com.study.team;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.channels.FileChannel;
import java.nio.ByteBuffer;
import java.nio.file.StandardOpenOption;
import java.util.Locale;

public final class Persistence {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private Persistence() {
    }

    public static String sanitize(String value) {
        String raw = value == null ? "" : value.trim();
        String sanitized = raw.replaceAll("[^a-zA-Z0-9._-]+", "-")
                .replaceAll("^-+", "")
                .replaceAll("-+$", "");
        if (sanitized.isBlank()) {
            throw new IllegalArgumentException("teamName 不能为空");
        }
        return sanitized.toLowerCase(Locale.ROOT);
    }

    public static void writeTeam(Team team) throws IOException {
        writeJson(team.configPath(), team.snapshot());
    }

    public static Team readTeam(Path configPath) throws IOException {
        Team.Snapshot snapshot = JSON.readValue(configPath.toFile(), Team.Snapshot.class);
        return Team.fromSnapshot(snapshot);
    }

    public static <T> T readJson(Path file, Class<T> type, T defaultValue) throws IOException {
        if (!Files.exists(file)) {
            return defaultValue;
        }
        return JSON.readValue(file.toFile(), type);
    }

    public static void writeJson(Path file, Object value) throws IOException {
        writeBytes(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(value));
    }

    public static void writeBytes(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), ".write-", ".tmp");
        try {
            try (var channel = FileChannel.open(tmp, StandardOpenOption.WRITE)) {
                var data = ByteBuffer.wrap(bytes);
                while (data.hasRemaining()) channel.write(data);
                channel.force(true);
            }
            moveAtomic(tmp, file);
        } finally { Files.deleteIfExists(tmp); }
    }

    private static void moveAtomic(Path tmp, Path target) throws IOException {
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
