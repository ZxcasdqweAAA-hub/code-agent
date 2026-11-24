package com.study.team.registry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class AgentNameRegistry {
    private final Object lock = new Object();
    private final Map<String, String> byName = new LinkedHashMap<>();
    private final Map<String, String> byId = new LinkedHashMap<>();

    public void register(String name, String agentId) {
        if (name == null || name.isBlank() || agentId == null || agentId.isBlank()) {
            return;
        }
        synchronized (lock) {
            byName.put(name, agentId);
            byId.put(agentId, name);
        }
    }

    public void unregister(String name) {
        synchronized (lock) {
            String id = byName.remove(name);
            if (id != null) {
                byId.remove(id);
            }
        }
    }

    public Optional<String> resolve(String nameOrId) {
        if (nameOrId == null || nameOrId.isBlank()) {
            return Optional.empty();
        }
        synchronized (lock) {
            if (byId.containsKey(nameOrId)) {
                return Optional.of(nameOrId);
            }
            return Optional.ofNullable(byName.get(nameOrId));
        }
    }

    public Optional<String> nameOf(String agentId) {
        synchronized (lock) {
            return Optional.ofNullable(byId.get(agentId));
        }
    }
}
