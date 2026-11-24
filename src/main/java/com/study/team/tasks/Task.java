package com.study.team.tasks;

import java.util.List;

public record Task(
        String id,
        String title,
        String description,
        String assignee,
        Status status,
        List<String> blockedBy,
        List<String> blocks,
        long createdAt,
        long updatedAt,
        List<String> acceptanceCriteria,
        Assignment assignment,
        int attempt,
        Review review,
        AttemptResult result,
        List<AttemptResult> results,
        List<Review> reviews,
        String instruction
) {
    public Task {
        id = id == null ? "" : id;
        title = title == null ? "" : title;
        description = description == null ? "" : description;
        assignee = assignee == null ? "" : assignee;
        status = status == null ? Status.PENDING : status;
        blockedBy = blockedBy == null ? List.of() : List.copyOf(blockedBy);
        blocks = blocks == null ? List.of() : List.copyOf(blocks);
        createdAt = createdAt <= 0 ? System.currentTimeMillis() : createdAt;
        updatedAt = updatedAt <= 0 ? System.currentTimeMillis() : updatedAt;
        acceptanceCriteria = List.copyOf(acceptanceCriteria == null ? List.of() : acceptanceCriteria);
        assignment = assignment == null ? new Assignment(assignee, null) : assignment;
        if (attempt < 1) throw new IllegalArgumentException("Invalid attempt");
        review = review == null ? Review.pending(attempt) : review;
        if (review.attempt() != attempt || result != null && result.attempt() != attempt)
            throw new IllegalArgumentException("Task version mismatch");
        results = List.copyOf(results == null ? List.of() : results);
        reviews = List.copyOf(reviews == null ? List.of() : reviews);
        instruction = instruction == null ? "" : instruction;
    }

    public Task(String id, String title, String description, String assignee, Status status,
                List<String> blockedBy, List<String> blocks, long createdAt, long updatedAt) {
        this(id, title, description, assignee, status, blockedBy, blocks, createdAt, updatedAt,
                List.of(), new Assignment(assignee, null), 1, Review.pending(1), null, List.of(), List.of(), "");
    }
    public Status executionStatus() { return status; }
    public ReviewStatus reviewStatus() { return review.status(); }
}
