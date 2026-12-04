package com.example.platform.web.media;

import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.operation.application.TimelineBatchCommandMapper;
import com.example.platform.operation.application.TimelineOperationStep;
import com.example.platform.operation.batch.BatchInvocationPort;
import com.example.platform.operation.batch.BatchPreview;
import com.example.platform.operation.batch.OperationBatchContext;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.shared.authorization.CanonicalActor;
import com.example.platform.timeline.api.revision.TimelineRevisionQueries;
import com.example.platform.web.artifact.ShotDeliveries;
import com.example.platform.web.render.TimelineProjectAuthorizationService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class McpShotDeliveryReview {
    record Catalog(String projectId, List<ShotDeliveries.Delivery> deliveries) {}
    record Review(String projectId, ShotDeliveries.Delivery delivery, List<TimelineOperationStep> operations,
                  BatchPreview preview) {}

    private final TimelineProjectAuthorizationService access;
    private final ShotDeliveries deliveries;
    private final TimelineRevisionQueries revisions;
    private final TimelineBatchCommandMapper mapper;
    private final BatchInvocationPort batches;

    McpShotDeliveryReview(TimelineProjectAuthorizationService access, ShotDeliveries deliveries,
                          TimelineRevisionQueries revisions, TimelineBatchCommandMapper mapper,
                          BatchInvocationPort batches) {
        this.access = access;
        this.deliveries = deliveries;
        this.revisions = revisions;
        this.mapper = mapper;
        this.batches = batches;
    }

    Catalog list(CanonicalActor actor, String projectId) {
        String tenant = actor.tenantId();
        access.requireRead(tenant, projectId);
        return new Catalog(projectId, deliveries.list(tenant, projectId, null).stream()
                .filter(delivery -> delivery.proposed() != null).toList());
    }

    Review preview(CanonicalActor actor, String projectId, UUID runId) {
        String tenant = actor.tenantId();
        access.requireRead(tenant, projectId);
        var delivery = deliveries.list(tenant, projectId, runId.toString()).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var picture = delivery.proposed();
        if (picture == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "DELIVERY_NOT_READY");

        var request = delivery.request();
        if(request.cameraPreview()!=null) throw new IllegalArgumentException("Choose the camera rendition through the shared storyboard proposal");
        var previous = request.previous();
        var target = new TimelineBatchCommand.Target(request.placementId(), null, null, null, null);
        var parameters = new HashMap<String, Object>(Map.of("shotVersion", request.shotVersion(),
                "deliveryRunId", delivery.runId(), "fromArtifactId", previous.artifactId(),
                "fromContentDigest", previous.contentDigest(), "fromStreamId", previous.mediaStreamId(),
                "artifactId", picture.artifactId(), "contentDigest", picture.contentDigest(), "mediaStreamId", picture.mediaStreamId()));
        if (request.enhancement() != null) parameters.put("sourceOrigin", request.enhancement().start());
        var step = new TimelineOperationStep(OperationDefinition.V3.REPLACE_SHOT_RENDITION.definitionId().value(), target, parameters);
        var head = revisions.findHead(projectId, tenant)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var command = new TimelineBatchCommand(UUID.randomUUID().toString(), head.id(), head.contentHash(),
                null, List.of(step));
        var preview = batches.preview(mapper.toBatchRequest(tenant, projectId, command),
                OperationBatchContext.preview(actor, "mcp-media"));
        return new Review(projectId, delivery, command.operations(), preview);
    }
}
