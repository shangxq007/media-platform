package com.example.platform.timeline.api.review;
import java.time.OffsetDateTime;
public final class ReviewRecords { private ReviewRecords() {}
    public record ProjectReviewSummary(int open, int approved, int changesRequested,
                                       int merged, int total, int openComments) {}

    public record ReviewRow(String id, String projectId, String tenantId, String revisionId,
                             String authorUserId, String title, String description,
                             String status, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public record CommentRow(String id, String reviewId, String threadId, String revisionId,
                               String entityRef, String authorUserId, String content,
                               OffsetDateTime createdAt, ReviewFrameAnchor frameAnchor, FrameCommentStatus frameStatus,
                               String frameStatusVersion) {}

    public enum FrameCommentStatus { OPEN, RESOLVED }

    public record FrameCommentTransition(CommentRow current, boolean stale) {}

    public record ThreadRow(String id, String reviewId, String entityRef, String diffId,
                              String status, OffsetDateTime createdAt) {}

    public record DecisionRow(String id, String reviewId, String reviewerUserId,
                                String decision, OffsetDateTime createdAt) {}
}
