package com.example.platform.web.render;

import com.example.platform.operation.application.GardenExpoRoughCutPlanner;
import com.example.platform.operation.batch.BatchException;
import com.example.platform.shared.web.TenantContext;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/render/projects/{projectId}/timeline/revisions/{revisionId}/garden-expo-rough-cut")
public final class GardenExpoRoughCutController {
    private final GardenExpoRoughCutPlanner planner;
    private final TimelineProjectAuthorizationService authorization;

    public GardenExpoRoughCutController(GardenExpoRoughCutPlanner planner, TimelineProjectAuthorizationService authorization) {
        this.planner = planner;
        this.authorization = authorization;
    }

    @PostMapping
    public ResponseEntity<GardenExpoRoughCutPlanner.Plan> plan(@PathVariable String projectId, @PathVariable String revisionId,
            @RequestBody GardenExpoRoughCutPlanner.Request request) {
        String tenant = TenantContext.get();
        authorization.requireRead(tenant, projectId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(planner.plan(tenant, projectId, revisionId, request));
    }

    @PostMapping("/preflight")
    public ResponseEntity<GardenExpoRoughCutPlanner.Preflight> preflight(@PathVariable String projectId,
            @PathVariable String revisionId, @RequestBody GardenExpoRoughCutPlanner.PreflightRequest request) {
        String tenant = TenantContext.get();
        authorization.requireRead(tenant, projectId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(planner.preflight(tenant, projectId, revisionId, request));
    }

    @ExceptionHandler(BatchException.class)
    public ProblemDetail pinnedRevision(BatchException failure) {
        HttpStatus status = switch (failure.code()) {
            case BASE_REVISION_NOT_FOUND -> HttpStatus.NOT_FOUND;
            case STALE_BASE_REVISION -> HttpStatus.CONFLICT;
            default -> HttpStatus.BAD_REQUEST;
        };
        return ProblemDetail.forStatusAndDetail(status, failure.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ProblemDetail invalidRequest(IllegalArgumentException failure) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, failure.getMessage());
    }
}
