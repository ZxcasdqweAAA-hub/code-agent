package com.study.team;
import com.study.team.tasks.*;
import java.util.List;
public final class TeamResults {
    private TeamResults() {}
    public record Created(String teamId, String teamName, String leadId, boolean createdTeam, List<TaskSummary> tasks) {
        public Created { tasks = List.copyOf(tasks); }
    }
    public record TaskSummary(String taskId, String title, String assignee, String agentId, int attempt,
                              Status executionStatus, ReviewStatus reviewStatus) {
        public static TaskSummary of(Task task) {
            return new TaskSummary(task.id(), task.title(), task.assignment().memberName(), task.assignment().agentId(),
                    task.attempt(), task.executionStatus(), task.reviewStatus());
        }
    }
}
