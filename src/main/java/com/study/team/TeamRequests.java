package com.study.team;
import java.util.List;
public final class TeamRequests {
    private TeamRequests() {}
    public record TaskInput(String title, String description, List<String> acceptanceCriteria, String assignee) {
        public TaskInput {
            if (title == null || title.isBlank() || description == null || description.isBlank())
                throw new IllegalArgumentException("Task title and description are required");
            if (acceptanceCriteria == null || acceptanceCriteria.isEmpty()
                    || acceptanceCriteria.stream().anyMatch(s -> s == null || s.isBlank()))
                throw new IllegalArgumentException("Task acceptance criteria are required");
            acceptanceCriteria = List.copyOf(acceptanceCriteria);
            assignee = assignee == null ? "" : assignee.trim();
            if (assignee.equalsIgnoreCase("lead")) throw new IllegalArgumentException("Lead is not a teammate assignee");
        }
    }
}
