package com.study.team;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public final class Team {
    private String name;
    private String sanitizedName;
    private String leadAgentId;
    private String description;
    private Instant createdAt;
    private BackendType backend;
    private Path configDir;
    private Path configPath;
    private List<TeammateInfo> members;

    public Team() {
        this.members = new ArrayList<>();
    }

    public Team(String name, String sanitizedName, String leadAgentId, String description,
                Instant createdAt, BackendType backend, Path configDir, Path configPath,
                List<TeammateInfo> members) {
        this.name = name;
        this.sanitizedName = sanitizedName;
        this.leadAgentId = leadAgentId;
        this.description = description == null ? "" : description;
        this.createdAt = createdAt == null ? Instant.now() : createdAt;
        this.backend = backend == null ? BackendType.IN_PROCESS : backend;
        this.configDir = configDir;
        this.configPath = configPath;
        this.members = members == null ? new ArrayList<>() : new ArrayList<>(members);
    }

    public synchronized String name() {
        return name;
    }

    public synchronized String sanitizedName() {
        return sanitizedName;
    }

    public synchronized String leadAgentId() {
        return leadAgentId;
    }

    public synchronized String description() {
        return description;
    }

    public synchronized Instant createdAt() {
        return createdAt;
    }

    public synchronized BackendType backend() {
        return backend;
    }

    public synchronized Path configDir() {
        return configDir;
    }

    public synchronized Path configPath() {
        return configPath;
    }

    public synchronized List<TeammateInfo> members() {
        return List.copyOf(members);
    }

    public synchronized Optional<TeammateInfo> member(String nameOrId) {
        return members.stream()
                .filter(member -> member.name().equalsIgnoreCase(nameOrId) || member.agentId().equals(nameOrId))
                .findFirst();
    }

    synchronized void replaceMembers(List<TeammateInfo> members) {
        this.members = members == null ? new ArrayList<>() : new ArrayList<>(members);
    }

    synchronized void replaceMember(TeammateInfo updated) {
        List<TeammateInfo> next = new ArrayList<>();
        boolean replaced = false;
        for (TeammateInfo member : members) {
            if (member.name().equalsIgnoreCase(updated.name()) || member.agentId().equals(updated.agentId())) {
                next.add(updated);
                replaced = true;
            } else {
                next.add(member);
            }
        }
        if (!replaced) {
            next.add(updated);
        }
        members = next;
    }

    synchronized void removeMember(String nameOrId) {
        members.removeIf(member -> member.name().equalsIgnoreCase(nameOrId) || member.agentId().equals(nameOrId));
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(name, sanitizedName, leadAgentId, description, createdAt.toEpochMilli(), backend,
                configDir.toString(), configPath.toString(), List.copyOf(members));
    }

    static Team fromSnapshot(Snapshot snapshot) {
        return new Team(snapshot.name(), snapshot.sanitizedName(), snapshot.leadAgentId(),
                snapshot.description(), Instant.ofEpochMilli(snapshot.createdAt()), snapshot.backend(),
                Path.of(snapshot.configDir()), Path.of(snapshot.configPath()), snapshot.members());
    }

    public record Snapshot(
            String name,
            String sanitizedName,
            String leadAgentId,
            String description,
            long createdAt,
            BackendType backend,
            String configDir,
            String configPath,
            List<TeammateInfo> members
    ) {
    }
}
