package com.example.platform.notification.app;

import static com.example.platform.typedschema.jooq.generated.notification.tables.NotificationDelivery.NOTIFICATION_DELIVERY;
import static com.example.platform.typedschema.jooq.generated.notification.tables.NotificationEvent.NOTIFICATION_EVENT;

import com.example.platform.notification.api.ingress.NotificationInboundEvent;
import com.example.platform.artifact.api.event.ArtifactCreatedEvent;
import com.example.platform.render.api.event.RenderJobCreatedEvent;
import com.example.platform.render.api.event.RenderJobStatusChangedEvent;
import com.example.platform.timeline.api.event.TimelineMergedEvent;
import com.example.platform.timeline.api.event.TimelineRestoredEvent;
import com.example.platform.timeline.api.event.TimelineReviewApprovedEvent;
import com.example.platform.timeline.api.event.TimelineReviewRejectedEvent;
import com.example.platform.timeline.api.event.TimelineReviewChangesRequestedEvent;
import com.example.platform.timeline.api.event.TimelineReviewCommentAddedEvent;
import com.example.platform.timeline.api.event.TimelineReviewThreadResolvedEvent;
import com.example.platform.artifact.api.event.AssetEnrichedEvent;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.jooq.DSLContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@org.springframework.transaction.annotation.Transactional
public class NotificationEventHandler {
    private static final Logger log = LoggerFactory.getLogger(NotificationEventHandler.class);

    private final DSLContext dsl;

    public NotificationEventHandler(DSLContext dsl) {
        this.dsl = dsl;
    }

    @EventListener
    public void onRenderJobCreated(RenderJobCreatedEvent event) {
        log.info("NotificationEventHandler: RenderJobCreatedEvent for job={}", event.renderJobId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent(
                "render.job.created",
                event.renderJobId(),
                Map.of("renderJobId", event.renderJobId(), "projectId", event.projectId(),
                        "profile", event.profile(), "tenantId", event.tenantId())
        ));
    }

    @EventListener
    public void onRenderJobStatusChanged(RenderJobStatusChangedEvent event) {
        log.info("NotificationEventHandler: RenderJobStatusChangedEvent for job={}, {} -> {}",
                event.renderJobId(), event.oldStatus(), event.newStatus());
        String eventType = switch (event.newStatus()) {
            case COMPLETED -> "render.job.completed";
            case FAILED -> "render.job.failed";
            case SELECTING_PROVIDER -> "render.job.ai_processing";
            case EXECUTING -> "render.job.rendering";
            default -> "render.job.status.changed";
        };
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent(
                eventType,
                event.renderJobId(),
                Map.of("renderJobId", event.renderJobId(), "projectId", event.projectId(),
                        "oldStatus", event.oldStatus().name(), "newStatus", event.newStatus().name(), "tenantId", event.tenantId())
        ));
    }




    @EventListener
    public void onArtifactCreated(ArtifactCreatedEvent event) {
        log.info("NotificationEventHandler: ArtifactCreatedEvent for artifact={}", event.artifactId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent(
                "artifact.created",
                event.artifactId(),
                Map.of("artifactId", event.artifactId(), "renderJobId", event.renderJobId(),
                        "projectId", event.projectId(), "tenantId", event.tenantId())
        ));
    }

    @EventListener
    public void handle(NotificationInboundEvent event) {
        var delivery=com.example.platform.outbox.api.event.OutboxDeliveryContext.require();
        com.example.platform.shared.web.TenantGuard.assertSameTenant(delivery.tenantId());
        handleFact(delivery.tenantId(), "notification-outbox:"+delivery.tenantId()+":"+delivery.eventId(),event);
    }

    private void handleFact(String tenantId, String factKey, NotificationInboundEvent event) {
        var eventId = "nev_" + java.util.UUID.nameUUIDFromBytes(
                factKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        int inserted = dsl.insertInto(NOTIFICATION_EVENT)
                .columns(NOTIFICATION_EVENT.ID, NOTIFICATION_EVENT.EVENT_TYPE, NOTIFICATION_EVENT.SUBJECT_ID, NOTIFICATION_EVENT.PAYLOAD, NOTIFICATION_EVENT.CREATED_AT, NOTIFICATION_EVENT.EVENT_TENANT, NOTIFICATION_EVENT.EVENT_SCOPE)
                .values(eventId, event.eventType(), event.subjectId(), NotificationPayloadJson.toJson(event.payload()), LocalDateTime.now(ZoneOffset.UTC), tenantId, "TENANT")
                // V14 also enforces uniqueness on (id, event_tenant). Concurrent inserts can hit either index.
                .onConflictDoNothing().execute();
        if (inserted == 0) {
            if (!dsl.fetchExists(NOTIFICATION_EVENT, NOTIFICATION_EVENT.ID.eq(eventId)
                    .and(NOTIFICATION_EVENT.EVENT_TENANT.eq(tenantId)).and(NOTIFICATION_EVENT.EVENT_SCOPE.eq("TENANT"))
                    .and(NOTIFICATION_EVENT.EVENT_TYPE.eq(event.eventType()))
                    .and(NOTIFICATION_EVENT.SUBJECT_ID.eq(event.subjectId())))) {
                throw new IllegalStateException("Notification identity conflict");
            }
            return;
        }

        // V1 carries a resource identity and untrusted template data. Neither the
        // actor nor any payload field is an authorized audience. Only the addressed
        // publisher receives a recipient and can evaluate preferences and bindings.
        dsl.insertInto(NOTIFICATION_DELIVERY)
                .set(NOTIFICATION_DELIVERY.ID, "ndl_" + java.util.UUID.randomUUID())
                .set(NOTIFICATION_DELIVERY.EVENT_ID, eventId)
                .set(NOTIFICATION_DELIVERY.EVENT_TENANT, tenantId)
                .set(NOTIFICATION_DELIVERY.EVENT_SCOPE, "TENANT")
                .set(NOTIFICATION_DELIVERY.CHANNEL, "NONE")
                .set(NOTIFICATION_DELIVERY.PROVIDER_CODE, "NONE")
                .set(NOTIFICATION_DELIVERY.STATUS, "UNAVAILABLE")
                .set(NOTIFICATION_DELIVERY.RESPONSE_PAYLOAD, "NO_TRUSTED_RECIPIENT")
                .set(NOTIFICATION_DELIVERY.ATTEMPT_COUNT, 0)
                .set(NOTIFICATION_DELIVERY.CREATED_AT, LocalDateTime.now(ZoneOffset.UTC))
                .execute();
    }

    @EventListener
    public void onTimelineMerged(TimelineMergedEvent event) {
        log.info("NotificationEventHandler: TimelineMerged for merge={}", event.mergeRevisionId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent("timeline.merged", event.mergeRevisionId(),
                Map.of("tenantId",event.tenantId(),"projectId",event.projectId(), "mergeRevisionId", event.mergeRevisionId())));
    }

    @EventListener
    public void onTimelineRestored(TimelineRestoredEvent event) {
        log.info("NotificationEventHandler: TimelineRestored for new={}", event.newRevisionId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent("timeline.restored", event.newRevisionId(),
                Map.of("tenantId",event.tenantId(),"projectId",event.projectId(), "restoredFrom", event.restoredFromRevisionId())));
    }

    @EventListener
    public void onReviewApproved(TimelineReviewApprovedEvent event) {
        log.info("NotificationEventHandler: ReviewApproved for review={}", event.reviewId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent("review.approved", event.reviewId(),
                Map.of("tenantId",event.tenantId(),"projectId",event.projectId(),"reviewId", event.reviewId(), "targetType", "TIMELINE",
                        "targetId", event.revisionId())));
    }

    @EventListener
    public void onReviewRejected(TimelineReviewRejectedEvent event) {
        log.info("NotificationEventHandler: ReviewRejected for review={}", event.reviewId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent("review.rejected", event.reviewId(),
                Map.of("tenantId",event.tenantId(),"projectId",event.projectId(),"reviewId", event.reviewId(), "targetType", "TIMELINE",
                        "targetId", event.revisionId())));
    }

    @EventListener
    public void onReviewChangesRequested(TimelineReviewChangesRequestedEvent event) {
        log.info("NotificationEventHandler: ReviewChangesRequested for review={}", event.reviewId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent("review.changes_requested", event.reviewId(),
                Map.of("tenantId",event.tenantId(),"projectId",event.projectId(),"reviewId", event.reviewId(), "reviewerUserId", event.reviewerUserId())));
    }

    @EventListener
    public void onReviewCommentAdded(TimelineReviewCommentAddedEvent event) {
        log.info("NotificationEventHandler: ReviewCommentAdded for comment={}", event.commentId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent("review.comment.added", event.commentId(),
                Map.of("tenantId",event.tenantId(),"projectId",event.projectId(),"reviewId", event.reviewId(), "authorUserId", event.authorUserId())));
    }

    @EventListener
    public void onReviewThreadResolved(TimelineReviewThreadResolvedEvent event) {
        log.info("NotificationEventHandler: ReviewThreadResolved for thread={}", event.threadId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent("review.thread.resolved", event.threadId(),
                Map.of("tenantId",event.tenantId(),"projectId",event.projectId(),"reviewId", event.reviewId(), "threadId", event.threadId())));
    }

    @EventListener
    public void onAssetEnriched(AssetEnrichedEvent event) {
        log.info("NotificationEventHandler: AssetEnriched for asset={}", event.assetId());
        handleFact(event.tenantId(), event.factKey(), new NotificationInboundEvent("asset.enriched", event.assetId(),
                Map.of("assetId", event.assetId(), "status", event.enrichmentStatus(), "tenantId", event.tenantId(), "projectId", event.projectId())));
    }
}
