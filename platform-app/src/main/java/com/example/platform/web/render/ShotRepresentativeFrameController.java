package com.example.platform.web.render;

import com.example.platform.config.render.ShotRepresentativeFrames;
import com.example.platform.shared.web.TenantContext;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/render/projects/{projectId}/timeline/revisions/{revisionId}/shot-frame")
public class ShotRepresentativeFrameController {
    private final ShotRepresentativeFrames frames;
    private final TimelineProjectAuthorizationService authorization;

    public ShotRepresentativeFrameController(ShotRepresentativeFrames frames,
                                             TimelineProjectAuthorizationService authorization) {
        this.frames = frames;
        this.authorization = authorization;
    }

    @GetMapping
    public ResponseEntity<?> read(@PathVariable String projectId, @PathVariable String revisionId,
                                  @RequestParam String contentHash, @RequestParam String trackId,
                                  @RequestParam String clipId) {
        String tenant = TenantContext.get();
        authorization.requireRead(tenant, projectId);
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(frames.read(tenant, projectId, revisionId, contentHash, trackId, clipId));
        } catch (ShotRepresentativeFrames.Unavailable unavailable) {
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
            var problem = ProblemDetail.forStatusAndDetail(status, detail);
            problem.setProperty("code", unavailable.failure.name());
            return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(problem);
        }
    }
}
