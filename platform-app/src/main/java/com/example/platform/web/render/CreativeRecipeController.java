package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.creative.CreativeRecipeLibrary;
import com.example.platform.operation.application.CreativeRecipeDefinition.Primitive;
import com.example.platform.operation.batch.BatchCommitResult;
import com.example.platform.operation.batch.BatchException;
import com.example.platform.timeline.semantics.effect.PictureChannel;
import com.example.platform.timeline.semantics.effect.PictureLayer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/tenants/{tenantId}/projects/{projectId}/creative-recipes")
public class CreativeRecipeController {
    private static final com.fasterxml.jackson.databind.ObjectMapper INPUT = com.fasterxml.jackson.databind.json.JsonMapper.builder()
            .enable(com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES,
                    com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES)
            .disable(com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .build();
    private static <T> T decode(String body, Class<T> type) {
        try {
            T input = INPUT.readValue(body,type);
            if (input == null) throw new IllegalArgumentException("Supply the complete recipe request");
            return input;
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid recipe field, type or missing pin at " +
                    (invalid instanceof com.fasterxml.jackson.databind.JsonMappingException mapped ? mapped.getPath().stream()
                        .map(path -> path.getFieldName() == null ? Integer.toString(path.getIndex()) : path.getFieldName())
                        .collect(java.util.stream.Collectors.joining(".")) : "request"));
        }
    }

    private final CreativeRecipeLibrary library;
    private final TimelineProjectAuthorizationService auth;
    public CreativeRecipeController(CreativeRecipeLibrary library, TimelineProjectAuthorizationService auth) {
        this.library = library;
        this.auth = auth;
    }

    @GetMapping
    public List<CreativeRecipeLibrary.Version> list(@PathVariable String tenantId,@PathVariable String projectId) {
        return library.list(tenantId,projectId);
    }

    @GetMapping("/capabilities")
    public Map<String,Object> capabilities(@PathVariable String tenantId,@PathVariable String projectId) {
        auth.requireRead(tenantId,projectId);
        return Map.of("slot","project-local verified upright square-pixel picture placement",
                "clock","placement-local rational seconds, half-open; preserve offsets without time scaling",
                "jointFeasibility","POST timeline-operations/batch/v2/discover with the exact ordered operations, ref and revision pins",
                "formalOutput","Check the revision-pinned render plan separately",
                "definitions",Arrays.stream(Primitive.values()).map(p -> Map.of("id",p.definition.definitionId().value(),
                        "version",p.definition.version().toString(),"parameters",parameters(p))).toList());
    }
    private static Object parameters(Primitive primitive) {
        return switch (primitive) {
            case TRANSFORM -> Map.of("position","integer [-16000000,16000000] composition micros",
                    "scale","integer [1,10000000] source scale micros","rotation","integer [-180000000,180000000) clockwise microdegrees",
                    "crop","nonempty rectangle [0,1000000] source micros","opacity","integer [0,1000000]",
                    "pivot","x/y [0,1000000] cropped-source micros; mirrorX/mirrorY booleans");
            case LAYER -> Map.of("blend",PictureLayer.Blend.values(),"shape",PictureLayer.Shape.values(),
                    "center","integer [-16000000,16000000] source micros","size","integer [1,16000000] source micros",
                    "angle","integer [-3600000000,3600000000] microdegrees","feather","integer [0,500000] source micros",
                    "inverted","boolean");
            case CHANNELS -> Arrays.stream(PictureChannel.Property.values()).map(p -> Map.of("property",p.name(),
                    "minimum",p.minimum(),"maximum",p.maximum(),"maxKeys",PictureChannel.MAX_KEYS,
                    "unit",p == PictureChannel.Property.OPACITY ? "scalar" : p == PictureChannel.Property.ROTATION || p == PictureChannel.Property.MASK_ANGLE
                        ? "microdegrees" : "micros","space",p.isMask() ? "source" : "composition",
                    "type",p == PictureChannel.Property.OPACITY ? "number" : "integer",
                    "interpolation",List.of("LINEAR","HOLD","SMOOTHSTEP","CUBIC_BEZIER"))).toList();
        };
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreativeRecipeLibrary.Version create(@PathVariable String tenantId,@PathVariable String projectId,@io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @io.swagger.v3.oas.annotations.media.Content(schema = @io.swagger.v3.oas.annotations.media.Schema(implementation = CreativeRecipeLibrary.Save.class))) @RequestBody String input) {
        return library.save(tenantId,projectId,null,decode(input,CreativeRecipeLibrary.Save.class));
    }
    @PostMapping("/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public CreativeRecipeLibrary.Version publish(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String id,@io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @io.swagger.v3.oas.annotations.media.Content(schema = @io.swagger.v3.oas.annotations.media.Schema(implementation = CreativeRecipeLibrary.Save.class))) @RequestBody String input) {
        return library.save(tenantId,projectId,id,decode(input,CreativeRecipeLibrary.Save.class));
    }
    @PutMapping("/{id}/grants/{destination}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void share(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String id,@PathVariable String destination) {
        library.share(tenantId,projectId,id,destination,true);
    }
    @DeleteMapping("/{id}/grants/{destination}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String id,@PathVariable String destination) {
        library.share(tenantId,projectId,id,destination,false);
    }
    @PostMapping("/{id}/archive")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archive(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String id,@RequestParam int expectedVersion) {
        library.archive(tenantId,projectId,id,expectedVersion);
    }
    @PostMapping("/{id}/versions/{version}/preview")
    public CreativeRecipeLibrary.Review preview(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String id,
            @PathVariable int version,@io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @io.swagger.v3.oas.annotations.media.Content(schema = @io.swagger.v3.oas.annotations.media.Schema(implementation = CreativeRecipeLibrary.Adoption.class))) @RequestBody String request) {
        return library.preview(tenantId,projectId,id,version,decode(request,CreativeRecipeLibrary.Adoption.class));
    }
    @PostMapping("/{id}/versions/{version}/apply")
    public ResponseEntity<BatchCommitResult> apply(@PathVariable String tenantId,@PathVariable String projectId,@PathVariable String id,
            @PathVariable int version,@io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content = @io.swagger.v3.oas.annotations.media.Content(schema = @io.swagger.v3.oas.annotations.media.Schema(implementation = CreativeRecipeLibrary.Adoption.class))) @RequestBody String request,@RequestHeader("If-Match") String confirmation) {
        var result = library.apply(tenantId,projectId,id,version,decode(request,CreativeRecipeLibrary.Adoption.class),TimelineBatchOperationController.planDigest(confirmation));
        return ResponseEntity.status(BatchCommitResult.APPLIED.equals(result.status()) && !result.replayed() ? HttpStatus.CREATED : HttpStatus.OK).body(result);
    }

    @ExceptionHandler(BatchException.class)
    ResponseEntity<ProblemDetail> rejected(BatchException failure) { return TimelineBatchOperationController.rejection(failure); }
    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ProblemDetail> invalid(IllegalArgumentException failure) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST,failure.getMessage()));
    }
}
