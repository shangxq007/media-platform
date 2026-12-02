package com.example.platform.web.artifact;

import com.example.platform.artifact.app.ArtifactSourceFactsQuery;
import com.example.platform.artifact.contract.ShotRendition;
import com.example.platform.operation.application.ShotDeliveryReview;
import com.example.platform.operation.application.PictureSourceRequirement;
import com.example.platform.operation.operation.OperationParameters.ReplaceShotRenditionParameters;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.digest.CanonicalCommandFingerprint;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.Objects;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.api.revision.TimelineRevisionCommands;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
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
    public static final String SUPER_RESOLUTION_2X = "SUPER_RESOLUTION_2X";

    public record Request(String baseRevisionId, String baseContentHash, String placementId,
                          String pass, SourceInterval enhancement) {}
    public record SourceInterval(String start, String end) {
        public SourceInterval {
            if (start == null || end == null || !start.matches("0|[0-9]{1,10}/[1-9][0-9]{0,8}")
                    || !end.matches("[0-9]{1,10}/[1-9][0-9]{0,8}")) {
                throw new IllegalArgumentException("Use a bounded exact source interval in seconds");
            }
            var startTime = MediaTime.parse(start);
            var endTime = MediaTime.parse(end);
            if (endTime.compareTo(startTime) <= 0 || endTime.subtract(startTime).isGreaterThan(MediaTime.ofTicks(4, 1))) {
                throw new IllegalArgumentException("Select a picture interval greater than zero and at most four seconds");
            }
            start = startTime.toString();
            end = endTime.toString();
        }
    }
    public record Pin(String artifactId, String contentDigest, String mediaStreamId) {}
    public record Input(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                        Pin previous, @JsonInclude(JsonInclude.Include.NON_NULL) ShotRendition.Intent intent,
                        String pass, @JsonInclude(JsonInclude.Include.NON_NULL) SourceInterval enhancement) {}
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

    private record SelectedPicture(TimelineDocument document, TimelineClip clip) {}
    public record PictureWindow(String start, String end) {
        static PictureWindow of(PictureSourceRequirement.Window window) {
            return window == null ? null : new PictureWindow(window.start().toString(), window.end().toString());
        }
    }
    public record PictureRequirement(PictureWindow placement, PictureWindow outgoingExtra, PictureWindow required) {}

    public PictureRequirement pictureRequirement(String tenant, String project, String baseRevisionId,
                                                 String baseContentHash, String placementId) {
        var selected = selectedPicture(tenant, project, baseRevisionId, baseContentHash, placementId);
        var picture = enhancementRequirement(selected);
        return new PictureRequirement(PictureWindow.of(picture.placement()), PictureWindow.of(picture.outgoingExtra()),
                PictureWindow.of(picture.required()));
    }

    private SelectedPicture selectedPicture(String tenant, String project, String baseRevisionId,
                                            String baseContentHash, String placementId) {
        if (baseRevisionId == null || placementId == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Revision and placement are required");
        var revision = revisions.findById(tenant, baseRevisionId);
        if (revision == null || !project.equals(revision.productId()))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Project revision unavailable");
        if (!revision.semanticContext().timelineContentDigest().equals(baseContentHash))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Revision content hash mismatch");
        var document = revisions.findPayloadDocument(tenant, baseRevisionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Project revision unavailable"));
        var clip = document.getTracks().stream().filter(t -> t.type() == TrackType.VIDEO)
                .flatMap(t -> t.clips().stream()).filter(c -> placementId.equals(c.getClipId().value()))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Picture placement unavailable"));
        return new SelectedPicture(document, clip);
    }

    private static PictureSourceRequirement enhancementRequirement(SelectedPicture selected) {
        var clip = selected.clip();
        if (!"MEDIA_STREAM".equals(clip.getSourceKind())
                || !ConstantRateTemporalMapping.identity().equals(clip.getTemporalMapping())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Select a forward 1× picture placement");
        }
        return PictureSourceRequirement.resolve(selected.document(), clip);
    }

    public ShotProductionReceipt start(String tenant, String project, String key, Request request) {
        if (request.pass() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Requested pass is required");
        var selected = selectedPicture(tenant, project, request.baseRevisionId(), request.baseContentHash(), request.placementId());
        var clip = selected.clip();
        var previous = new Pin(clip.getArtifactId(), clip.getContentDigest(), clip.getMediaStreamId());
        var source = new ArtifactId(previous.artifactId());
        var digest = ContentDigest.sha256(previous.contentDigest());
        final Input input;
        if (SUPER_RESOLUTION_2X.equals(request.pass())) {
            var interval = request.enhancement();
            if (interval == null) throw new IllegalArgumentException("2× super-resolution requires a source interval");
            var start = MediaTime.parse(interval.start());
            var end = MediaTime.parse(interval.end());
            var missing = enhancementRequirement(selected).missingFrom(start, end);
            if (!missing.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Missing required picture " +
                        missing.stream().map(PictureSourceRequirement.Window::display)
                                .collect(java.util.stream.Collectors.joining(" and ")) + " s.");
            }
            var sourceFacts = facts.findForVideoPlayback(tenant, project, source, digest).orElseThrow(() ->
                    new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Picture source unavailable"));
            if (sourceFacts.streams().stream().anyMatch(stream ->
                    stream.streamId().equals(previous.mediaStreamId()) && stream.stillImage())) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Select timed video for 2× super-resolution");
            }
            sourceFacts.videoIssue(previous.mediaStreamId(), start, end, false).ifPresent(issue -> {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, issue.message());
            });
            var version = CanonicalCommandFingerprint.builder("media-enhancement.2x.v1")
                    .required("artifact", previous.artifactId()).required("digest", previous.contentDigest())
                    .required("stream", previous.mediaStreamId()).required("start", interval.start())
                    .required("end", interval.end()).sha256Hex();
            input = new Input(request.baseRevisionId(), request.baseContentHash(), request.placementId(),
                    version, previous, null, request.pass(), interval);
        } else {
            if (request.enhancement() != null) throw new IllegalArgumentException("Unexpected enhancement interval for camera shot");
            var pass = ShotRendition.Pass.valueOf(request.pass());
            var rendition = facts.shotRendition(tenant, project, source, digest).orElseThrow(() ->
                    new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Placement has no registered shot"));
            input = new Input(request.baseRevisionId(), request.baseContentHash(), request.placementId(),
                    rendition.shotVersion(), previous, rendition.intent(), pass.name(), null);
        }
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
                && Objects.equals(d.request().enhancement() == null ? null : d.request().enhancement().start(), pins.sourceOrigin())
                && d.request().previous().equals(new Pin(pins.fromArtifactId(), pins.fromContentDigest(), pins.fromStreamId()))
                && d.proposed().equals(new Pin(pins.artifactId(), pins.contentDigest(), pins.mediaStreamId())));
    }
}
