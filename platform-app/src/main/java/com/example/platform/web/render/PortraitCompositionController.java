package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.operation.application.PortraitCompositionRecipe;
import com.example.platform.operation.batch.BatchException;
import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.timeline.app.TimelineDocumentJsonSerializer;
import com.example.platform.shared.web.TenantContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/render/projects/{projectId}/timeline/revisions/{revisionId}/portrait-composition-plan")
public final class PortraitCompositionController {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();
    private final PortraitCompositionRecipe recipe;
    private final TimelineProjectAuthorizationService authorization;

    public PortraitCompositionController(PortraitCompositionRecipe recipe, TimelineProjectAuthorizationService authorization) {
        this.recipe = recipe;
        this.authorization = authorization;
    }

    public record Preview(String recipe, TimelineBatchCommand batch, String batchDigest, String candidateContentHash,
            String canonicalTimelineJson, String backgroundClipId, String foregroundClipId) {}

    @PostMapping
    public ResponseEntity<Preview> preview(@PathVariable String projectId,
            @PathVariable String revisionId, @RequestBody String body) {
        String tenant = TenantContext.get();
        var actor = authorization.requireRead(tenant, projectId);
        var plan = recipe.preview(tenant, projectId, revisionId, actor, decode(body));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Preview(
                plan.recipe(), plan.batch(), plan.batchDigest(), plan.candidateContentHash(),
                TimelineDocumentJsonSerializer.serialize(plan.candidate()), plan.backgroundClipId(), plan.foregroundClipId()));
    }

    static PortraitCompositionRecipe.Request decode(String body) {
        try {
            return JSON.readValue(body, PortraitCompositionRecipe.Request.class);
        } catch (JsonProcessingException malformed) {
            throw new IllegalArgumentException("Invalid portrait recipe JSON");
        }
    }

    @ExceptionHandler(BatchException.class)
    public ProblemDetail invalidPlan(BatchException failure) {
        var status = switch (failure.code()) {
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
