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
    public record SceneDependency(com.example.platform.web.render.ProjectCreativeVersions.Pin mesh,
                                  com.example.platform.web.render.ProjectCreativeVersions.Pin material,String importOrigin,
                                  String sourceUnit,double unitToMetres,double instanceScale,
                                  com.example.platform.artifact.contract.CameraMotion.Point translationM,double yawDegrees,
                                  String lightingProfile) {}
    public record SceneInput(com.example.platform.web.render.ProjectCreativeVersions.Pin pin,
                             com.example.platform.web.render.SurfaceScene definition,List<SceneDependency> dependencies) {
        public SceneInput(com.example.platform.web.render.ProjectCreativeVersions.Pin pin,
                          com.example.platform.web.render.SurfaceScene definition) {this(pin,definition,List.of());}
    }
    public record CameraPreview(ShotRendition.CameraSource source,String evaluator,String convention,
                                double gateWidthMm,double gateHeightMm,int width,int height,int fps,
                                String scene,List<com.example.platform.artifact.contract.CameraMotion.CameraSample> samples,
                                @JsonInclude(JsonInclude.Include.NON_NULL) SceneInput surface) {}
    /** Private workflow serialization. Public delivery reads use PublicInput. */
    @Schema(hidden=true)
    public record Input(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                        Pin previous, @JsonInclude(JsonInclude.Include.NON_NULL) ShotRendition.Intent intent,
                        String pass, @JsonInclude(JsonInclude.Include.NON_NULL) SourceInterval enhancement,
                        @JsonInclude(JsonInclude.Include.NON_NULL) CameraPreview cameraPreview,
                        @JsonInclude(JsonInclude.Include.NON_NULL) ShotGeneration.PublicProduction generation) {
        public Input(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                     Pin previous, ShotRendition.Intent intent, String pass, SourceInterval enhancement, CameraPreview cameraPreview) {
            this(baseRevisionId,baseContentHash,placementId,shotVersion,previous,intent,pass,enhancement,cameraPreview,null);
        }
    }
    public record PublicSceneInput(com.example.platform.web.render.ProjectCreativeVersions.Pin pin) {}
    public record PublicCameraPreview(ShotRendition.CameraSource source,String evaluator,String convention,
                                     double gateWidthMm,double gateHeightMm,int width,int height,int fps,
                                     String scene,List<com.example.platform.artifact.contract.CameraMotion.CameraSample> samples,
                                     @JsonInclude(JsonInclude.Include.NON_NULL) PublicSceneInput surface) {}
    @Schema(name="ShotProductionInput")
    public record PublicInput(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                              Pin previous, @JsonInclude(JsonInclude.Include.NON_NULL) ShotRendition.Intent intent,
                              String pass, @JsonInclude(JsonInclude.Include.NON_NULL) SourceInterval enhancement,
                              @JsonInclude(JsonInclude.Include.NON_NULL) PublicCameraPreview cameraPreview,
                              @JsonInclude(JsonInclude.Include.NON_NULL) ShotGeneration.PublicProduction generation) {}
    /** Private workflow serialization. Never returned by a controller or included in public OpenAPI. */
    @Schema(hidden=true)
    public record RunInput(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                           Pin previous, ShotRendition.Intent intent, String pass, SourceInterval enhancement,
                           CameraPreview cameraPreview, ShotGeneration.Production generation) {
        public RunInput(String baseRevisionId, String baseContentHash, String placementId, String shotVersion,
                        Pin previous, ShotRendition.Intent intent, String pass, SourceInterval enhancement, CameraPreview cameraPreview) {
            this(baseRevisionId,baseContentHash,placementId,shotVersion,previous,intent,pass,enhancement,cameraPreview,null);
        }
    }
    public enum Admission { ACCEPTED }
    public record ShotProductionReceipt(
            @JsonProperty(required = true) @Schema(format = "uuid") String runId,
            @JsonProperty(required = true) Admission admission) {}
    public record Delivery(String deliveryId, String runId, String status, PublicInput request, Pin proposed) {}
    @Schema(hidden=true)
    public record InternalSceneRun(String runId, String status, SceneInput scene,
                                   ShotRendition.CameraSource motion) {}

    private final TimelineRevisionCommands revisions;
    private final ArtifactSourceFactsQuery facts;
    private final WorkflowRunService runs;

    public ShotDeliveries(TimelineRevisionCommands revisions, ArtifactSourceFactsQuery facts, WorkflowRunService runs) {
        this.revisions = revisions;
        this.facts = facts;
        this.runs = runs;
    }

    private record SelectedPicture(TimelineDocument document, String track, TimelineClip clip) {}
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
        return document.getTracks().stream().filter(t -> t.type() == TrackType.VIDEO)
                .flatMap(t -> t.clips().stream().filter(c -> placementId.equals(c.getClipId().value()))
                        .map(c -> new SelectedPicture(document,t.trackId(),c)))
                .findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Picture placement unavailable"));
    }

    public record ClockSample(String revisionId,String placementId,String rangeStart,String outputTime,String timelineTime,
                              String sourceCursor,String shotTime,String alignment,String shotVersion) {}

    public ClockSample clock(String tenant,String project,String revision,String hash,String placement,String rangeStart,String outputTime) {
        var selected=selectedPicture(tenant,project,revision,hash,placement);
        var clip=selected.clip();
        var start=com.example.platform.artifact.contract.CameraMotion.clock(rangeStart,"rangeStart");
        var output=com.example.platform.artifact.contract.CameraMotion.clock(outputTime,"outputTime");
        var at=start.add(output);
        if(!"MEDIA_STREAM".equals(clip.getSourceKind()) || at.isLessThan(clip.getStartTime()) || !at.isLessThan(clip.getEndTime()))
            throw new IllegalArgumentException("Select a media placement covering the output instant");
        var source=com.example.platform.timeline.semantics.clip.TimelineSourcePlayback.cursor(selected.track(),clip,at);
        var rendition=facts.shotRendition(tenant,project,new ArtifactId(clip.getArtifactId()),ContentDigest.sha256(clip.getContentDigest()));
        return new ClockSample(revision,placement,start.toString(),output.toString(),at.toString(),source.toString(),
                rendition.isPresent()?source.toString():null,rendition.isPresent()?"SHOT_ZERO_AT_SOURCE_ZERO":"UNKNOWN",
                rendition.map(ShotRendition::shotVersion).orElse(null));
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
                    version, previous, null, request.pass(), interval,null);
        } else {
            if (request.enhancement() != null) throw new IllegalArgumentException("Unexpected enhancement interval for camera shot");
            var pass = ShotRendition.Pass.valueOf(request.pass());
            var rendition = facts.shotRendition(tenant, project, source, digest).orElseThrow(() ->
                    new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Placement has no registered shot"));
            if(rendition.cameraSource()!=null) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "Use the pinned camera preview command for this motion");
            input = new Input(request.baseRevisionId(), request.baseContentHash(), request.placementId(),
                    rendition.shotVersion(), previous, rendition.intent(), pass.name(), null,null);
        }
        String runId = runs.startShotProduction(tenant, project, key, RunJson.write(Map.of("shot", input)));
        return new ShotProductionReceipt(runId, Admission.ACCEPTED);
    }

    public ShotProductionReceipt previewCamera(String tenant,String project,String key,com.example.platform.web.render.CameraLibrary.Manifest manifest) {
        return renderCamera(tenant, project, key, manifest, null, ShotRendition.Pass.PREVIS);
    }

    public ShotProductionReceipt renderCamera(String tenant, String project, String key,
            com.example.platform.web.render.CameraLibrary.Manifest manifest, SceneInput surface, ShotRendition.Pass pass) {
        var motion=manifest.motion();
        var setup=manifest.setup();
        if(Math.abs(setup.gateWidthMm()/setup.gateHeightMm()-16.0/9)>1e-9)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"The available preview supports a 16:9 active gate");
        var end=MediaTime.parse(motion.duration());
        var frames=java.math.BigInteger.valueOf(end.ticks()).multiply(java.math.BigInteger.valueOf(24))
                .divideAndRemainder(java.math.BigInteger.valueOf(end.timeScale()));
        if(frames[1].signum()!=0 || frames[0].signum()<=0 || frames[0].compareTo(java.math.BigInteger.valueOf(240))>0)
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,"Preview requires 1–240 whole frames at 24 fps");
        var samples=new java.util.ArrayList<com.example.platform.artifact.contract.CameraMotion.CameraSample>();
        for(int i=0;i<frames[0].intValueExact();i++)
            samples.add(com.example.platform.artifact.contract.CameraMotion.sample(setup,motion,MediaTime.ofFrames(i,24,1).toString()));
        var source=new ShotRendition.CameraSource(motion.shotId(),motion.duration(),manifest.motionVersion(),manifest.manifestDigest());
        var preview=new CameraPreview(source,manifest.evaluator(),manifest.convention(),setup.gateWidthMm(),setup.gateHeightMm(),
                1920,1080,24,surface == null ? "depth-landmarks.v1" : "surface-scene.v1",List.copyOf(samples),surface);
        var input=new Input(null,null,null,manifest.manifestDigest(),null,null,pass.name(),null,preview);
        String run=runs.startShotProduction(tenant,project,key,RunJson.write(Map.of("shot",input)));
        return new ShotProductionReceipt(run,Admission.ACCEPTED);
    }
    public List<Delivery> list(String tenant, String project, String runId) {
        return runs.shotDeliveries(tenant, project, runId).stream().map(ShotDeliveries::view).toList();
    }

    /** Internal dependency projection for authorized project services; never exposed by an HTTP controller. */
    public List<InternalSceneRun> internalSceneRuns(String tenant, String project) {
        return runs.shotDeliveries(tenant, project, null).stream().map(run -> {
            var node = RunJson.read(run.input(), JsonNode.class).required("shot");
            var input = RunJson.read(node.textValue(), RunInput.class);
            var preview = input.cameraPreview();
            return preview == null || preview.surface() == null ? null
                    : new InternalSceneRun(run.id(), run.status(), preview.surface(), preview.source());
        }).filter(Objects::nonNull).toList();
    }

    private static Delivery view(WorkflowRunStore.ShotRun run) {
        var input = RunJson.read(RunJson.read(run.input(), JsonNode.class).required("shot").textValue(), RunInput.class);
        var preview=input.cameraPreview();
        var publicPreview=preview==null?null:new PublicCameraPreview(preview.source(),preview.evaluator(),preview.convention(),
                preview.gateWidthMm(),preview.gateHeightMm(),preview.width(),preview.height(),preview.fps(),preview.scene(),preview.samples(),
                preview.surface()==null?null:new PublicSceneInput(preview.surface().pin()));
        var publicInput=new PublicInput(input.baseRevisionId(),input.baseContentHash(),input.placementId(),input.shotVersion(),input.previous(),
                input.intent(),input.pass(),input.enhancement(),publicPreview,
                input.generation()==null?null:ShotGeneration.PublicProduction.from(input.generation()));
        var pin = "SUCCEEDED".equals(run.status()) && run.output() != null ? RunJson.read(run.output(), Pin.class) : null;
        return new Delivery(run.id() + "/picture", run.id(), run.status(), publicInput, pin);
    }

    @Override
    public boolean matches(String tenant, String project, String placement, ReplaceShotRenditionParameters pins) {
        return list(tenant, project, pins.deliveryRunId()).stream().anyMatch(d -> d.proposed() != null
                && placement.equals(d.request().placementId()) && d.request().shotVersion().equals(pins.shotVersion())
                && Objects.equals(d.request().enhancement() == null ? null : d.request().enhancement().start(), pins.sourceOrigin())
                && d.request().previous().equals(new Pin(pins.fromArtifactId(), pins.fromContentDigest(), pins.fromStreamId()))
                && d.proposed().equals(new Pin(pins.artifactId(), pins.contentDigest(), pins.mediaStreamId())));
    }
}
