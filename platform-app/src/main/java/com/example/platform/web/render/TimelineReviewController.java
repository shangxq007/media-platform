package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.timeline.api.review.ReviewFrameAnchor;
import com.example.platform.timeline.api.review.ReviewRecords;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.UUID;
import com.example.platform.timeline.api.review.TimelineComments;
import com.example.platform.timeline.api.review.ReviewQueries;
import com.example.platform.timeline.api.review.TimelineReviews;
import com.example.platform.timeline.api.review.ReviewDecisions;
import com.example.platform.timeline.api.review.TimelineReviews.MergeGuardResult;
import com.example.platform.timeline.diff.merge.EntityKind;
import com.example.platform.timeline.diff.merge.EntityRef;
import com.example.platform.timeline.diff.merge.ReviewDecision;
import com.example.platform.timeline.diff.merge.TimelineComment;
import com.example.platform.shared.web.TenantContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.CacheControl;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/render/projects/{projectId}/timeline/reviews")
@Tag(name = "Timeline Reviews", description = "Review workflow for timeline revisions")
public class TimelineReviewController {

    private final TimelineReviews reviewService;
    private final TimelineComments commentService;
    private final ReviewDecisions decisionService;
    private final TimelineProjectAuthorizationService projectAuthorization;

    public TimelineReviewController(TimelineReviews reviewService,
                                     TimelineComments commentService,
                                     ReviewDecisions decisionService,
                                     TimelineProjectAuthorizationService projectAuthorization) {
        this.reviewService = reviewService;
        this.commentService = commentService;
        this.decisionService = decisionService;
        this.projectAuthorization = projectAuthorization;
    }

    @PostMapping
    @Operation(summary = "Create a review for a timeline revision")
    public ResponseEntity<ReviewResponse> createReview(
            @PathVariable String projectId,
            @RequestBody CreateReviewRequest body) {
        String actorId = projectAuthorization.requireWrite(TenantContext.get(), projectId).actorId();
        var review = reviewService.createReview(projectId,
                body.revisionId(), actorId, body.title(), body.description());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(toResponse(requireOwnedReview(projectId, review.reviewId())));
    }

    @GetMapping
    @Operation(summary = "List reviews for a project")
    public List<ReviewResponse> listReviews(
            @PathVariable String projectId,
            @RequestParam(defaultValue = "30") int limit) {
        projectAuthorization.requireRead(TenantContext.get(), projectId);
        return reviewService.listReviews(projectId, TenantContext.get(), limit).stream()
                .map(TimelineReviewController::toResponse)
                .toList();
    }

    @GetMapping("/{reviewId}")
    @Operation(summary = "Get review with comments and threads")
    public ResponseEntity<ReviewDetailResponse> getReview(
            @PathVariable String projectId,
            @PathVariable String reviewId) {
        projectAuthorization.requireRead(TenantContext.get(), projectId);
        return java.util.Optional.of(requireOwnedReview(projectId, reviewId))
                .map(r -> {
                    var comments = commentService.listComments(reviewId);
                    var threads = commentService.listThreads(reviewId);
                    var decisions = decisionService.listDecisions(reviewId);
                    var guard = reviewService.checkMergeGuard(reviewId);
                    return ResponseEntity.ok(toDetailResponse(r, comments, threads, decisions, guard));
                })
                .orElse(ResponseEntity.notFound().build());
    }

    @GetMapping("/comments")
    @Operation(summary = "List project review comments without creating a review")
    public List<CommentResponse> listProjectComments(@PathVariable String projectId) {
        projectAuthorization.requireRead(TenantContext.get(), projectId);
        return commentService.listProjectComments(projectId).stream().map(TimelineReviewController::toCommentResponse).toList();
    }

    @GetMapping("/comments/{commentId}/frame")
    @Operation(summary = "Read one saved frame comment in the authorized project")
    public ResponseEntity<CommentResponse> getFrameComment(@PathVariable String projectId, @PathVariable String commentId) {
        projectAuthorization.requireRead(TenantContext.get(), projectId);
        var found = commentService.findFrameComment(projectId, commentId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.NOT_FOUND, "frame comment not found in project"));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(toCommentResponse(found));
    }

    @PostMapping("/comments")
    @Operation(summary = "Post a revision-anchored frame comment")
    public ResponseEntity<CommentResponse> addFrameComment(@PathVariable String projectId,
                                                            @RequestBody AddCommentRequest body) {
        String actorId = projectAuthorization.requireWrite(TenantContext.get(), projectId).actorId();
        return postFrame(projectId, null, actorId, body);
    }

    @PostMapping("/{reviewId}/comments")
    @Operation(summary = "Add a comment to a review")
    public ResponseEntity<CommentResponse> addComment(
            @PathVariable String projectId,
            @PathVariable String reviewId,
            @RequestBody AddCommentRequest body) {
        String actorId = projectAuthorization.requireWrite(TenantContext.get(), projectId).actorId();
        requireOwnedReview(projectId, reviewId);
        if (body.frameAnchor() != null || body.requestId() != null) return postFrame(projectId, reviewId, actorId, body);
        EntityRef ref = body.entityKind() != null && body.entityId() != null
                ? new EntityRef(EntityKind.valueOf(body.entityKind()), body.entityId())
                : null;
        TimelineComment comment = commentService.addComment(
                reviewId, body.revisionId(), body.threadId(), ref,
                actorId, body.content());
        return ResponseEntity.status(HttpStatus.CREATED).body(toCommentResponse(comment));
    }

    private ResponseEntity<CommentResponse> postFrame(String projectId, String reviewId, String actorId, AddCommentRequest body) {
        if (body.frameAnchor() == null || body.requestId() == null || body.threadId() != null
                || body.entityId() != null || body.entityKind() != null) {
            throw new IllegalArgumentException("A frame comment requires its anchor and request ID instead of a thread or entity");
        }
        var row = commentService.addFrameComment(projectId, reviewId, body.revisionId(), actorId, body.content(),
                body.frameAnchor(), body.requestId());
        return ResponseEntity.status(HttpStatus.CREATED).body(toCommentResponse(row));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ProblemDetail invalidReviewRequest() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,
                "Invalid review request body. Provide the frame anchor or expected status version required by this operation.");
    }

    @GetMapping("/{reviewId}/comments")
    @Operation(summary = "List comments on a review")
    public List<CommentResponse> listComments(
            @PathVariable String projectId,
            @PathVariable String reviewId) {
        projectAuthorization.requireRead(TenantContext.get(), projectId);
        requireOwnedReview(projectId, reviewId);
        return commentService.listComments(reviewId).stream()
                .map(TimelineReviewController::toCommentResponse)
                .toList();
    }

    @PostMapping("/comments/{commentId}/resolve")
    @Operation(summary = "Resolve one saved frame comment")
    public ResponseEntity<CommentResponse> resolveFrameComment(@PathVariable String projectId, @PathVariable String commentId,
                                                                @RequestBody FrameStatusRequest body) {
        return transitionFrameComment(projectId, commentId, ReviewRecords.FrameCommentStatus.RESOLVED, body);
    }

    @PostMapping("/comments/{commentId}/reopen")
    @Operation(summary = "Reopen one saved frame comment")
    public ResponseEntity<CommentResponse> reopenFrameComment(@PathVariable String projectId, @PathVariable String commentId,
                                                               @RequestBody FrameStatusRequest body) {
        return transitionFrameComment(projectId, commentId, ReviewRecords.FrameCommentStatus.OPEN, body);
    }

    private ResponseEntity<CommentResponse> transitionFrameComment(String projectId, String commentId,
                                          ReviewRecords.FrameCommentStatus status, FrameStatusRequest body) {
        projectAuthorization.requireWrite(TenantContext.get(), projectId);
        var result = commentService.transitionFrameComment(projectId, commentId, status, body.expectedVersion())
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.NOT_FOUND, "frame comment not found in project"));
        return ResponseEntity.status(result.stale() ? HttpStatus.CONFLICT : HttpStatus.OK)
                .body(toCommentResponse(result.current()));
    }

    @PostMapping("/{reviewId}/comments/{threadId}/resolve")
    @Operation(summary = "Resolve a comment thread")
    public ResponseEntity<Map<String, Object>> resolveThread(
            @PathVariable String projectId,
            @PathVariable String reviewId,
            @PathVariable String threadId) {
        projectAuthorization.requireWrite(TenantContext.get(), projectId);
        requireOwnedReview(projectId, reviewId);
        if (!commentService.resolveThread(reviewId, threadId)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.NOT_FOUND, "thread not found in review");
        }
        return ResponseEntity.ok(Map.of("threadId", threadId, "resolved", true));
    }

    @PostMapping("/{reviewId}/comments/{threadId}/reopen")
    @Operation(summary = "Reopen a resolved comment thread")
    public ResponseEntity<Map<String, Object>> reopenThread(
            @PathVariable String projectId,
            @PathVariable String reviewId,
            @PathVariable String threadId) {
        projectAuthorization.requireWrite(TenantContext.get(), projectId);
        requireOwnedReview(projectId, reviewId);
        if (!commentService.reopenThread(reviewId, threadId)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.NOT_FOUND, "thread not found in review");
        }
        return ResponseEntity.ok(Map.of("threadId", threadId, "reopened", true));
    }

    @PostMapping("/{reviewId}/approve")
    @Operation(summary = "Approve a review")
    public ResponseEntity<Map<String, Object>> approve(
            @PathVariable String projectId,
            @PathVariable String reviewId) {
        String reviewerUserId = projectAuthorization.requireWrite(
                TenantContext.get(), projectId).actorId();
        requireOwnedReview(projectId, reviewId);
        reviewService.approve(reviewId, reviewerUserId);
        return ResponseEntity.ok(Map.of("reviewId", reviewId, "status", "APPROVED"));
    }

    @PostMapping("/{reviewId}/request-changes")
    @Operation(summary = "Request changes on a review")
    public ResponseEntity<Map<String, Object>> requestChanges(
            @PathVariable String projectId,
            @PathVariable String reviewId) {
        String reviewerUserId = projectAuthorization.requireWrite(
                TenantContext.get(), projectId).actorId();
        requireOwnedReview(projectId, reviewId);
        reviewService.requestChanges(reviewId, reviewerUserId);
        return ResponseEntity.ok(Map.of("reviewId", reviewId, "status", "CHANGES_REQUESTED"));
    }

    @PostMapping("/{reviewId}/reject")
    @Operation(summary = "Reject a review")
    public ResponseEntity<Map<String, Object>> reject(
            @PathVariable String projectId,
            @PathVariable String reviewId) {
        String reviewerUserId = projectAuthorization.requireWrite(
                TenantContext.get(), projectId).actorId();
        requireOwnedReview(projectId, reviewId);
        reviewService.reject(reviewId);
        return ResponseEntity.ok(Map.of("reviewId", reviewId, "status", "CLOSED"));
    }

    @GetMapping("/{reviewId}/merge-guard")
    @Operation(summary = "Check if a review allows merge")
    public ResponseEntity<Map<String, Object>> checkMergeGuard(
            @PathVariable String projectId,
            @PathVariable String reviewId) {
        projectAuthorization.requireRead(TenantContext.get(), projectId);
        requireOwnedReview(projectId, reviewId);
        MergeGuardResult guard = reviewService.checkMergeGuard(reviewId);
        return ResponseEntity.ok(Map.of("reviewId", reviewId,
                "canMerge", guard.canMerge(), "reason", guard.reason() != null ? guard.reason() : ""));
    }

    private static ReviewResponse toResponse(ReviewRecords.ReviewRow r) {
        return new ReviewResponse(r.id(), r.projectId(), r.revisionId(),
                r.authorUserId(), r.title(), r.description(), r.status(),
                r.createdAt() != null ? r.createdAt().toString() : null,
                r.updatedAt() != null ? r.updatedAt().toString() : null);
    }

    private ReviewRecords.ReviewRow requireOwnedReview(
            String projectId, String reviewId) {
        return reviewService.getReview(projectId, TenantContext.get(), reviewId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.NOT_FOUND, "review not found"));
    }

    private static ReviewDetailResponse toDetailResponse(ReviewRecords.ReviewRow r,
                                                           List<ReviewRecords.CommentRow> comments,
                                                           List<ReviewRecords.ThreadRow> threads,
                                                           List<ReviewRecords.DecisionRow> decisions,
                                                           MergeGuardResult guard) {
        return new ReviewDetailResponse(
                toResponse(r),
                comments.stream().map(TimelineReviewController::toCommentResponse).toList(),
                threads.stream().map(TimelineReviewController::toThreadResponse).toList(),
                decisions.stream().map(TimelineReviewController::toDecisionResponse).toList(),
                new MergeGuardDto(guard.canMerge(), guard.reason()));
    }

    private static CommentResponse toCommentResponse(ReviewRecords.CommentRow c) {
        return new CommentResponse(c.id(), c.reviewId(), c.threadId(), c.revisionId(),
                c.entityRef(), c.authorUserId(), c.content(),
                c.createdAt() != null ? c.createdAt().toString() : null, c.frameAnchor(), c.frameStatus(),
                c.frameStatusVersion());
    }

    private static CommentResponse toCommentResponse(TimelineComment c) {
        return new CommentResponse(c.commentId(), c.reviewId(), c.threadId(), c.revisionId(),
                c.entityRef() != null ? c.entityRef().key() : null,
                c.authorUserId(), c.content(), c.createdAt().toString(), null, null, null);
    }

    private static ThreadResponse toThreadResponse(ReviewRecords.ThreadRow t) {
        return new ThreadResponse(t.id(), t.reviewId(), t.entityRef(), t.diffId(), t.status(),
                t.createdAt() != null ? t.createdAt().toString() : null);
    }

    private static DecisionResponse toDecisionResponse(ReviewRecords.DecisionRow d) {
        return new DecisionResponse(d.id(), d.reviewId(), d.reviewerUserId(), d.decision(),
                d.createdAt() != null ? d.createdAt().toString() : null);
    }

    public record CreateReviewRequest(String revisionId,
                                        String title, String description) {}

    public record AddCommentRequest(String threadId, String revisionId,
                                      String entityKind, String entityId,
                                      String content, ReviewFrameAnchor frameAnchor, UUID requestId) {}

    public record FrameStatusRequest(String expectedVersion) {}

    public record ReviewResponse(String reviewId, String projectId, String revisionId,
                                   String authorUserId, String title, String description,
                                   String status, String createdAt, String updatedAt) {}

    public record ReviewDetailResponse(ReviewResponse review, List<CommentResponse> comments,
                                         List<ThreadResponse> threads,
                                         List<DecisionResponse> decisions,
                                         MergeGuardDto mergeGuard) {}

    public record CommentResponse(String commentId, String reviewId, String threadId,
                                    String revisionId, String entityRef,
                                    String authorUserId, String content, String createdAt,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) ReviewFrameAnchor frameAnchor,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) ReviewRecords.FrameCommentStatus frameStatus,
                                    @JsonInclude(JsonInclude.Include.NON_NULL) String frameStatusVersion) {}

    public record ThreadResponse(String threadId, String reviewId, String entityRef,
                                   String diffId, String status, String createdAt) {}

    public record DecisionResponse(String decisionId, String reviewId, String reviewerUserId,
                                     String decision, String createdAt) {}

    public record MergeGuardDto(boolean canMerge, String reason) {}
}
