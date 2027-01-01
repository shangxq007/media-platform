package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/render/projects/{projectId}/timeline/revisions/{revisionId}/shot-labels")
@Tag(name = "Timeline Shot Labels", description = "Project editorial labels scoped to one saved revision")
public class TimelineShotLabelController {
    private final TimelineShotLabels labels;
    private final TimelineProjectAuthorizationService authorization;

    public TimelineShotLabelController(TimelineShotLabels labels, TimelineProjectAuthorizationService authorization) {
        this.labels = labels;
        this.authorization = authorization;
    }

    @GetMapping
    public ResponseEntity<TimelineShotLabels.Saved> read(@PathVariable String projectId, @PathVariable String revisionId,
                                                         @RequestParam String contentHash,
                                                         @RequestParam(required = false) Integer version) {
        String tenant = TenantContext.get();
        authorization.requireRead(tenant, projectId);
        var saved = labels.load(tenant, projectId, revisionId, contentHash, version).orElseThrow(TimelineShotLabelController::missing);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(saved);
    }

    @GetMapping("/sources")
    public ResponseEntity<List<TimelineShotLabels.Source>> sources(
            @PathVariable String projectId, @PathVariable String revisionId, @RequestParam String contentHash,
            @RequestParam(required = false) Integer beforeRevision, @RequestParam(required = false) Integer beforeVersion) {
        String tenant = TenantContext.get();
        authorization.requireRead(tenant, projectId);
        if ((beforeRevision == null) != (beforeVersion == null)) {
            throw new IllegalArgumentException("A saved shot label cursor requires both numbers");
        }
        var before = beforeRevision == null ? null : new TimelineShotLabels.Before(beforeRevision, beforeVersion);
        var sources = labels.sources(tenant, projectId, revisionId, contentHash, before)
                .orElseThrow(TimelineShotLabelController::missing);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(sources);
    }

    @PutMapping
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200",
            description = "Saved labels", useReturnTypeSchema = true)
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409",
            description = "Version conflict, with current labels when available", useReturnTypeSchema = true)
    public ResponseEntity<TimelineShotLabels.Saved> save(@PathVariable String projectId, @PathVariable String revisionId,
                                                         @RequestBody TimelineShotLabels.Save command) {
        String tenant = TenantContext.get();
        String actor = authorization.requireWrite(tenant, projectId).actorId();
        var result = labels.save(tenant, projectId, revisionId, actor, command).orElseThrow(TimelineShotLabelController::missing);
        return ResponseEntity.status(result.conflict() ? HttpStatus.CONFLICT : HttpStatus.OK)
                .cacheControl(CacheControl.noStore()).body(result.saved());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail badLabels(IllegalArgumentException error) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, error.getMessage());
    }

    private static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Shot label revision not found in this project");
    }
}
