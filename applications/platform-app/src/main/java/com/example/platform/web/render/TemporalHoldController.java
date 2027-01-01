package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.config.render.ShotRepresentativeFrames;
import com.example.platform.operation.application.TemporalHoldPlan;
import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.operation.batch.BatchException;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/render/projects/{projectId}/timeline/revisions/{revisionId}/temporal-hold-plan")
public final class TemporalHoldController {
    private final TemporalHoldPlan plan;
    private final ShotRepresentativeFrames presentations;
    private final TimelineProjectAuthorizationService authorization;

    public TemporalHoldController(TemporalHoldPlan plan, ShotRepresentativeFrames presentations,
                                  TimelineProjectAuthorizationService authorization) {
        this.plan = plan;
        this.presentations = presentations;
        this.authorization = authorization;
    }

    public record Preview(TimelineBatchCommand batch, String batchDigest, String candidateContentHash,
                          String canonicalTimelineJson, String sourcePosition, String nativePts, String timeBase,
                          byte[] png, String holdClipId, String resumeClipId) {}

    @PostMapping
    public ResponseEntity<Preview> preview(@PathVariable String projectId, @PathVariable String revisionId,
                                           @RequestBody TemporalHoldPlan.Request request) {
        String tenant = TenantContext.get();
        var actor = authorization.requireRead(tenant, projectId);
        var pin = new ShotRepresentativeFrames.Pin(projectId, revisionId, request.baseContentHash(),
                request.trackId(), request.clipId());
        var frame = presentations.presentationForHold(tenant, pin, request.at());
        var proposal = plan.preview(tenant, projectId, revisionId, actor, request, frame.position());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Preview(
                proposal.batch(), proposal.batchDigest(), proposal.candidateContentHash(),
                TimelineDocumentJsonSerializer.serialize(proposal.document()), proposal.sourcePosition(),
                frame.nativePts(), frame.timeBase(), frame.png(), proposal.holdClipId(), proposal.resumeClipId()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalid(IllegalArgumentException failure) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
    }

    @ExceptionHandler(BatchException.class)
    public ProblemDetail batchFailure(BatchException failure) {
        var status = switch (failure.code()) {
            case BASE_REVISION_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case STALE_BASE_REVISION -> HttpStatus.CONFLICT;
            default -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return ProblemDetail.forStatusAndDetail(status, failure.getMessage());
    }

    @ExceptionHandler(ShotRepresentativeFrames.Unavailable.class)
    public ProblemDetail frameUnavailable(ShotRepresentativeFrames.Unavailable failure) {
        var status = switch (failure.failure) {
            case REVISION_MISMATCH -> HttpStatus.CONFLICT;
            case SHOT_NOT_FOUND, SOURCE_UNAVAILABLE -> HttpStatus.NOT_FOUND;
            case BUSY -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.UNPROCESSABLE_ENTITY;
        };
        return ProblemDetail.forStatusAndDetail(status, "Cannot verify the selected source presentation: " + failure.failure);
    }
}
