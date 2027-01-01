package com.example.platform.timeline.app.review;
import com.example.platform.timeline.api.review.*;
import com.example.platform.timeline.api.event.*;
import com.example.platform.timeline.api.review.ReviewRecords.*;
import com.example.platform.timeline.infrastructure.review.TimelineReviewRepository;

import com.example.platform.timeline.diff.merge.ReviewDecision;
import com.example.platform.timeline.diff.merge.TimelineReview;
import com.example.platform.timeline.diff.merge.TimelineReview.ReviewStatus;
import com.example.platform.shared.web.TenantContext;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TimelineReviewService implements TimelineReviews {

    private final TimelineReviewRepository reviewRepository;

    private final ReviewAuthorization auth;
    private final ReviewEventPublisher events;
    private final com.example.platform.timeline.app.TimelineRevisionQueryService revisions;
    public TimelineReviewService(TimelineReviewRepository reviewRepository,ReviewAuthorization auth,ReviewEventPublisher events,com.example.platform.timeline.app.TimelineRevisionQueryService revisions) {
        this.reviewRepository = reviewRepository;this.auth=auth;this.events=events;this.revisions=revisions;
    }

    @Transactional
    public TimelineReview createReview(String projectId, String revisionId,
                                          String authorUserId, String title, String description) {
        String tenantId = com.example.platform.shared.web.TenantGuard.requireTenantId();
        var actor=auth.require(projectId,true);
        if(!actor.actorId().equals(authorUserId))throw new IllegalArgumentException("author must be authenticated actor");
        if(revisions.findById(projectId,tenantId,revisionId).isEmpty())throw new IllegalArgumentException("revision not found in project");
        String reviewId = ("trev_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        OffsetDateTime now = OffsetDateTime.now();
        reviewRepository.insertReview(reviewId, projectId, tenantId, revisionId,
                authorUserId, title, description, "OPEN", now);
        events.publish(new TimelineReviewCreatedEvent(new TimelineReviewReference(reviewId,new TimelineRevisionIdentity(tenantId,projectId,revisionId)),authorUserId,title,now.toInstant()));
        return TimelineReview.create(reviewId, projectId, tenantId, revisionId,
                authorUserId, title, description);
    }

    ReviewRow frameReview(String projectId, String tenantId, String revisionId, String authorUserId) {
        String id = TimelineCommentService.scopedId("tfr_", tenantId, projectId, revisionId);
        var now = OffsetDateTime.now(java.time.ZoneOffset.UTC);
        if (reviewRepository.insertFrameReviewIfAbsent(id, projectId, tenantId, revisionId, authorUserId, now)) {
            events.publish(new TimelineReviewCreatedEvent(new TimelineReviewReference(id,
                    new TimelineRevisionIdentity(tenantId, projectId, revisionId)),
                    authorUserId, "Frame comments", now.toInstant()));
        }
        return reviewRepository.findOwnedById(id, projectId, tenantId)
                .filter(row -> revisionId.equals(row.revisionId()))
                .orElseThrow(() -> new IllegalStateException("Frame review identity mismatch"));
    }

    public Optional<ReviewRow> getReview(
            String projectId, String tenantId, String reviewId) {
        com.example.platform.shared.web.TenantGuard.assertSameTenant(tenantId);auth.require(projectId,false);
        return reviewRepository.findOwnedById(reviewId, projectId, tenantId);
    }

    @Override
    public ProjectReviewSummary summarizeProject(String projectId, String tenantId) {
        com.example.platform.shared.web.TenantGuard.assertSameTenant(tenantId);
        auth.require(projectId, false);
        return reviewRepository.summarizeProject(projectId, tenantId);
    }

    public List<ReviewRow> listReviews(
            String projectId, String tenantId, int limit) {
        com.example.platform.shared.web.TenantGuard.assertSameTenant(tenantId);auth.require(projectId,false);
        return reviewRepository.listOwnedByProject(projectId, tenantId, Math.max(1,limit));
    }

    @Transactional
    public void approve(String reviewId, String reviewerUserId) {
        decide(reviewId,reviewerUserId,ReviewStatus.APPROVED.name(),"APPROVE");
    }

    @Transactional
    public void requestChanges(String reviewId, String reviewerUserId) {
        decide(reviewId,reviewerUserId,ReviewStatus.CHANGES_REQUESTED.name(),"REQUEST_CHANGES");
    }

    @Transactional
    public void reject(String reviewId) {
        decide(reviewId,null,ReviewStatus.CLOSED.name(),"REJECT");
    }

    ReviewRow requireReview(String id,boolean write) {
        if(write)reviewRepository.lock(id);
        var row=reviewRepository.findById(id).orElseThrow(()->new IllegalArgumentException("review not found in tenant"));
        auth.require(row.projectId(),write);return row;
    }
    private void decide(String id,String requestedActor,String status,String decision) {
        var row=requireReview(id,true);var actor=auth.require(row.projectId(),true);
        if(requestedActor!=null&&!actor.actorId().equals(requestedActor))throw new IllegalArgumentException("reviewer must be authenticated actor");
        if("CLOSED".equals(row.status())||"MERGED".equals(row.status()))throw new ReviewConflictException("review is closed");
        // No command ID exists on these actions. A retry is the same actor's current
        // decision while the aggregate already has that outcome; status alone is insufficient.
        var ownDecisions=reviewRepository.listDecisionsByReview(id).stream()
                .filter(d->actor.actorId().equals(d.reviewerUserId())).toList();
        if(status.equals(row.status()) && !ownDecisions.isEmpty()
                && decision.equals(ownDecisions.getLast().decision()))return;
        if(!status.equals(row.status()))reviewRepository.updateReviewStatus(id,status);
        String decisionId="rdec_"+java.util.UUID.randomUUID();var occurredAt=java.time.Instant.now();
        reviewRepository.insertDecision(decisionId,id,actor.actorId(),decision,OffsetDateTime.ofInstant(occurredAt,java.time.ZoneOffset.UTC));
        if(!"TIMELINE".equals(reviewRepository.targetType(id)))return;
        var reference=new TimelineReviewReference(id,new TimelineRevisionIdentity(row.tenantId(),row.projectId(),row.revisionId()));
        switch(decision){
         case "APPROVE" -> events.publish(new TimelineReviewApprovedEvent(reference,decisionId,actor.actorId(),occurredAt));
         case "REQUEST_CHANGES" -> events.publish(new TimelineReviewChangesRequestedEvent(reference,decisionId,actor.actorId(),occurredAt));
         case "REJECT" -> events.publish(new TimelineReviewRejectedEvent(reference,decisionId,actor.actorId(),occurredAt));
         default -> throw new IllegalArgumentException("unsupported decision");
        }
    }
    /**
     * Check whether a review allows merge.
     * Merge is blocked if: review is not APPROVED, or has pending REQUEST_CHANGES.
     */
    public MergeGuardResult checkMergeGuard(String reviewId) {
        String status = requireReview(reviewId, false).status();
        if ("APPROVED".equals(status) || "MERGED".equals(status)) {
            return MergeGuardResult.allowed();
        }
        if ("CHANGES_REQUESTED".equals(status)) {
            return MergeGuardResult.blocked("Changes requested — resolve before merging");
        }
        if ("OPEN".equals(status)) {
            List<DecisionRow> decisions =
                    reviewRepository.listDecisionsByReview(reviewId);
            boolean hasApproval = decisions.stream()
                    .anyMatch(d -> "APPROVE".equals(d.decision()));
            boolean hasBlocking = decisions.stream()
                    .anyMatch(d -> "REQUEST_CHANGES".equals(d.decision()));
            if (hasBlocking) {
                return MergeGuardResult.blocked("Review has pending change requests");
            }
            if (hasApproval) {
                return MergeGuardResult.allowed();
            }
            return MergeGuardResult.blocked("Review is OPEN — approval required");
        }
        return MergeGuardResult.blocked("Review is " + status + " — cannot merge");
    }

}
