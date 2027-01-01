package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.config.render.ShotRepresentativeFrames.Pin;
import com.example.platform.config.render.ShotRepresentativeFrames.Unavailable;
import com.example.platform.config.render.SourceCutCandidates;
import com.example.platform.shared.web.TenantContext;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/render/projects/{projectId}/timeline/revisions/{revisionId}/clip-cut-candidates")
public class SourceCutCandidateController {
    private final SourceCutCandidates candidates;
    private final TimelineProjectAuthorizationService authorization;

    public SourceCutCandidateController(SourceCutCandidates candidates, TimelineProjectAuthorizationService authorization) {
        this.candidates = candidates;
        this.authorization = authorization;
    }

    @GetMapping
    public ResponseEntity<?> read(@PathVariable String projectId, @PathVariable String revisionId,
                                  @RequestParam String contentHash, @RequestParam String trackId,
                                  @RequestParam String clipId, @RequestParam(required = false) Long boundaryPts) {
        String tenant = TenantContext.get();
        authorization.requireRead(tenant, projectId);
        Pin pin = new Pin(projectId, revisionId, contentHash, trackId, clipId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(boundaryPts == null
                ? candidates.scan(tenant, pin) : candidates.pair(tenant, pin, boundaryPts));
    }

    @ExceptionHandler(Unavailable.class)
    ResponseEntity<ProblemDetail> unavailable(Unavailable error) {
        var status = switch (error.failure) {
            case SHOT_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case REVISION_MISMATCH -> HttpStatus.CONFLICT;
            case SOURCE_UNAVAILABLE, BUSY -> HttpStatus.SERVICE_UNAVAILABLE;
            case NOT_TIMED_VIDEO, DECODE_UNAVAILABLE -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        String detail = switch (error.failure) {
            case SHOT_NOT_FOUND -> "The selected video clip was not found on this saved revision.";
            case REVISION_MISMATCH -> "The saved revision does not match the requested snapshot.";
            case SOURCE_UNAVAILABLE -> "The selected source version or video stream is unavailable.";
            case BUSY -> "Frame inspection is busy. Try again.";
            case NOT_TIMED_VIDEO -> "This clip is a still image, not timed video.";
            case DECODE_UNAVAILABLE -> "The selected source interval could not be decoded.";
        };
        return problem(status, error.failure.name(), detail);
    }

    @ExceptionHandler(SourceCutCandidates.Unavailable.class)
    ResponseEntity<ProblemDetail> unavailable(SourceCutCandidates.Unavailable error) {
        String detail = switch (error.failure) {
            case UNSUPPORTED_CLIP_MAPPING -> "Cut candidates require constant-rate playback.";
            case FRAME_LIMIT -> "This interval exceeds 4096 video frames. Trim it to a shorter range and try again.";
            case NO_VISIBLE_VIDEO_FRAMES -> "The selected source interval contains no video frames to analyze.";
            case CUT_BOUNDARY_UNAVAILABLE -> "That frame boundary is not strictly inside the used source interval.";
        };
        return problem(HttpStatus.UNPROCESSABLE_ENTITY, error.failure.name(), detail);
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String code, String detail) {
        var problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setProperty("code", code);
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(problem);
    }
}
