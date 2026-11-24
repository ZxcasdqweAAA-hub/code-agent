package com.study.team.tasks;
import java.util.List;
import java.util.Objects;
public record Review(int attempt, ReviewStatus status, String feedback, List<String> evidence,
                     String reviewerId, long at) {
    public Review {
        if (attempt < 1) throw new IllegalArgumentException("Invalid attempt");
        Objects.requireNonNull(status);
        feedback = feedback == null ? "" : feedback;
        evidence = List.copyOf(evidence == null ? List.of() : evidence);
        reviewerId = reviewerId == null ? "" : reviewerId;
        if (status != ReviewStatus.PENDING && (feedback.isBlank() || evidence.isEmpty() || reviewerId.isBlank()))
            throw new IllegalArgumentException("Review requires feedback, evidence and reviewer");
    }
    public static Review pending(int attempt) { return new Review(attempt, ReviewStatus.PENDING, "", List.of(), "", 0); }
}
