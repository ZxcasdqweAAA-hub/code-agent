package com.study.session;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.study.compact.SessionContext;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public final class SessionList {
    private static final ObjectMapper JSON = new ObjectMapper();

    private SessionList() {
    }

    public static List<SessionInfo> list(Path sessionsDir) throws IOException {
        if (sessionsDir == null || Files.notExists(sessionsDir)) {
            return List.of();
        }
        try (Stream<Path> stream = Files.list(sessionsDir)) {
            return stream.filter(Files::isDirectory)
                    .map(SessionList::toInfo)
                    .flatMap(java.util.Optional::stream)
                    .sorted(Comparator.comparing(SessionInfo::modifiedAt).reversed())
                    .toList();
        }
    }

    private static java.util.Optional<SessionInfo> toInfo(Path dir) {
        try {
            String id = dir.getFileName().toString();
            SessionContext.parseSessionTime(id);
            Path file = dir.resolve("conversation.jsonl");
            if (!Files.isRegularFile(file)) {
                return java.util.Optional.empty();
            }
            FirstLine first = firstUser(file);
            Instant modified = Files.getLastModifiedTime(file).toInstant();
            return java.util.Optional.of(new SessionInfo(
                    id,
                    truncate(first.title().isBlank() ? "(empty session)" : first.title(), 50),
                    modified,
                    first.model().isBlank() ? "unknown" : first.model(),
                    Files.size(file),
                    dir));
        } catch (Exception e) {
            return java.util.Optional.empty();
        }
    }

    private static FirstLine firstUser(Path file) throws IOException {
        String model = "";
        String title = "";
        try (BufferedReader reader = Files.newBufferedReader(file)) {
            String line;
            while ((line = reader.readLine()) != null) {
                try {
                    Entry entry = JSON.readValue(line, Entry.class);
                    if (model.isBlank() && entry.model() != null) {
                        model = entry.model();
                    }
                    if ("user".equals(entry.role())) {
                        title = entry.content() == null ? "" : entry.content();
                        break;
                    }
                } catch (Exception ignored) {
                    // Bad session lines are ignored in listing.
                }
            }
        }
        return new FirstLine(title, model);
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        String oneLine = text.replaceAll("\\R+", " ").strip();
        if (oneLine.length() <= max) {
            return oneLine;
        }
        return oneLine.substring(0, Math.max(0, max - 1)) + "…";
    }

    private record FirstLine(String title, String model) {
    }
}
