package com.example.platform.web.artifact;

import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.operation.application.ShotDeliveryReview;
import com.example.platform.operation.operation.OperationParameters.ReplaceShotRenditionParameters;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.workflow.run.RunJson;
import com.example.platform.workflow.run.WorkflowRunService;
import com.example.platform.workflow.run.WorkflowRunStore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.Map;

@Service
public class ShotDeliveries implements ShotDeliveryReview {
    public record Request(String baseRevisionId, String baseContentHash, String placementId, ShotRendition.Pass pass) {}
    public record Pin(String artifactId, String contentDigest, String mediaStreamId) {}
    public record Input(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                        Pin previous, ShotRendition.Intent intent, ShotRendition.Pass pass) {}
    public enum Admission { ACCEPTED }
    public record ShotProductionReceipt(
            @JsonProperty(required = true) @Schema(format = "uuid") String runId,
            @JsonProperty(required = true) Admission admission) {}
    public record Delivery(String deliveryId, String runId, String status, Input request, Pin proposed) {}

    private final TimelineRevisionCommands revisions;
    private final ArtifactSourceFactsQuery facts;
    private final WorkflowRunService runs;

    public ShotDeliveries(TimelineRevisionCommands revisions, ArtifactSourceFactsQuery facts, WorkflowRunService runs) {
        this.revisions = revisions;
        this.facts = facts;
        this.runs = runs;
    }

    public ShotProductionReceipt start(String tenant, String project, String key, Request request) {
        if (request.baseRevisionId() == null || request.placementId() == null || request.pass() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Revision, placement and requested pass are required");
        var revision = revisions.findById(tenant, request.baseRevisionId());
        if (revision == null || !project.equals(revision.productId()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project revision unavailable");
        if (!revision.semanticContext().timelineContentDigest().equals(request.baseContentHash()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Revision content hash mismatch");
        var clip = revisions.findPayloadDocument(tenant, request.baseRevisionId()).stream()
                .flatMap(d -> d.getTracks().stream()).filter(t -> t.type() == TrackType.VIDEO)
                .flatMap(t -> t.clips().stream()).filter(c -> request.placementId().equals(c.getClipId().value()))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Picture placement unavailable"));
        var previous = new Pin(clip.getArtifactId(), clip.getContentDigest(), clip.getMediaStreamId());
        var rendition = facts.shotRendition(tenant, project, new ArtifactId(previous.artifactId()),
                ContentDigest.sha256(previous.contentDigest())).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Placement has no registered shot"));
        var input = new Input(request.baseRevisionId(), request.baseContentHash(), request.placementId(),
                rendition.shotVersion(), previous, rendition.intent(), request.pass());
        String runId = runs.startShotProduction(tenant, project, key, RunJson.write(Map.of("shot", input)));
        return new ShotProductionReceipt(runId, Admission.ACCEPTED);
    }

    public List<Delivery> list(String tenant, String project, String runId) {
        return runs.shotDeliveries(tenant, project, runId).stream().map(ShotDeliveries::view).toList();
    }

    private static Delivery view(WorkflowRunStore.ShotRun run) {
        var input = RunJson.read(RunJson.read(run.input(), JsonNode.class).required("shot").textValue(), Input.class);
        var pin = "SUCCEEDED".equals(run.status()) && run.output() != null ? RunJson.read(run.output(), Pin.class) : null;
        return new Delivery(run.id() + "/picture", run.id(), run.status(), input, pin);
    }

    @Override
    public boolean matches(String tenant, String project, String placement, ReplaceShotRenditionParameters pins) {
        return list(tenant, project, pins.deliveryRunId()).stream().anyMatch(d -> d.proposed() != null
                && d.request().placementId().equals(placement) && d.request().shotVersion().equals(pins.shotVersion())
                && d.request().previous().equals(new Pin(pins.fromArtifactId(), pins.fromContentDigest(), pins.fromStreamId()))
                && d.proposed().equals(new Pin(pins.artifactId(), pins.contentDigest(), pins.mediaStreamId())));
    }
}
