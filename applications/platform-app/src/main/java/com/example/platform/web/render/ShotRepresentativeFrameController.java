package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.config.render.ShotRepresentativeFrames;
import com.example.platform.config.render.ShotLabelModelTrial;
import java.util.UUID;
import com.example.platform.shared.web.TenantContext;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/render/projects/{projectId}/timeline/revisions/{revisionId}/shot-frame")
public class ShotRepresentativeFrameController {
    private final ShotRepresentativeFrames frames;
    private final TimelineProjectAuthorizationService authorization;
    private final ShotLabelModelTrial model;

    public ShotRepresentativeFrameController(ShotRepresentativeFrames frames,
                                             TimelineProjectAuthorizationService authorization, ShotLabelModelTrial model) {
        this.frames = frames;
        this.authorization = authorization;
        this.model = model;
    }

    @GetMapping
    public ResponseEntity<?> read(@PathVariable String projectId, @PathVariable String revisionId,
                                  @RequestParam String contentHash, @RequestParam String trackId,
                                  @RequestParam String clipId, @RequestParam(required = false) String sourceTime) {
        String tenant = TenantContext.get();
        authorization.requireRead(tenant, projectId);
        if (sourceTime != null) {
            com.example.platform.shared.time.MediaTime sample;
            try {
                if (!sourceTime.matches("[0-9]{1,19}/[1-9][0-9]{0,18}")) throw new IllegalArgumentException();
                sample = com.example.platform.shared.time.MediaTime.parse(sourceTime);
            } catch (IllegalArgumentException invalid) {
                return problem(HttpStatus.BAD_REQUEST, "INVALID_SOURCE_TIME", "Use an exact nonnegative source time.");
            }
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(frames.read(tenant, projectId, revisionId, contentHash, trackId, clipId, sample));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(frames.read(tenant, projectId, revisionId, contentHash, trackId, clipId));
    }

    public record Request(UUID requestId, String pngSha256, String vocabularyId, int vocabularyVersion) {}

    @PostMapping("/suggestion")
    public ResponseEntity<?> suggest(@PathVariable String projectId, @PathVariable String revisionId,
            @RequestParam String contentHash, @RequestParam String trackId, @RequestParam String clipId,
            @RequestBody Request request) {
        String tenant = TenantContext.get();
        authorization.requireRead(tenant, projectId);
        if (request.requestId() == null || request.pngSha256() == null || !request.pngSha256().matches("[0-9a-f]{64}")) {
            return problem(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "The visible frame evidence is required.");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                model.suggest(tenant, projectId, revisionId, contentHash, trackId, clipId, request.requestId(), request.pngSha256(),
                        request.vocabularyId(), request.vocabularyVersion()));
    }

    @ExceptionHandler(ShotRepresentativeFrames.Unavailable.class)
    ResponseEntity<ProblemDetail> frameFailure(ShotRepresentativeFrames.Unavailable unavailable) {
        var status = switch (unavailable.failure) {
            case SHOT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case REVISION_MISMATCH -> HttpStatus.CONFLICT;
            case SOURCE_UNAVAILABLE, BUSY -> HttpStatus.SERVICE_UNAVAILABLE;
            case NOT_TIMED_VIDEO, DECODE_UNAVAILABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        String detail = switch (unavailable.failure) {
            case SHOT_NOT_FOUND -> "The selected video clip was not found on this saved revision.";
            case REVISION_MISMATCH -> "The saved revision no longer matches the requested snapshot.";
            case SOURCE_UNAVAILABLE -> "The selected source version or video stream is unavailable.";
            case BUSY -> "Frame inspection is busy. Select the clip again to retry.";
            case NOT_TIMED_VIDEO -> "This clip is a still image, not timed video.";
            case DECODE_UNAVAILABLE -> "The selected source could not be decoded at the sample time.";
        };
        return problem(status, unavailable.failure.name(), detail);
    }

    @ExceptionHandler(ShotLabelModelTrial.Rejected.class)
    ResponseEntity<ProblemDetail> modelFailure(ShotLabelModelTrial.Rejected rejected) {
        return switch (rejected.failure) {
            case NOT_PERMITTED -> problem(HttpStatus.FORBIDDEN, "TRIAL_NOT_PERMITTED", "This frame is outside the approved local trial.");
            case FRAME_MISMATCH -> problem(HttpStatus.CONFLICT, "FRAME_MISMATCH", "The visible frame no longer matches the saved source.");
            case MODEL_UNAVAILABLE -> problem(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_UNAVAILABLE", "The approved local model is unavailable.");
            case INVALID_MODEL_OUTPUT -> problem(HttpStatus.BAD_GATEWAY, "INVALID_MODEL_OUTPUT", "The model returned an invalid observation.");
            case BUSY -> problem(HttpStatus.SERVICE_UNAVAILABLE, "MODEL_BUSY", "The local model is busy.");
        };
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(problem);
    }
}
