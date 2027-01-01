package com.example.platform.web.render;

import com.example.platform.security.TimelineProjectAuthorizationService;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.timeline.canonicalmodel.CanonicalTransition;
import com.example.platform.timeline.canonicalmodel.HorizontalPushDirection;
import com.example.platform.timeline.canonicalmodel.HorizontalWipeDirection;
import com.example.platform.timeline.canonicalmodel.VerticalPushDirection;
import com.example.platform.timeline.canonicalmodel.VerticalWipeDirection;
import com.example.platform.timeline.canonicalmodel.WipeCurve;
import com.example.platform.timeline.canonicalmodel.WipeRevealDirection;
import com.example.platform.timeline.semantics.effect.BasicVideoEffect;
import com.example.platform.timeline.semantics.effect.PictureLayer;
import static com.example.platform.operation.operation.OperationDefinition.V3.*;
import com.example.platform.operation.application.TimelineOperationWireContract;
import com.example.platform.operation.application.TimelineOperationWireContract.Description;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/tenants/{tenantId}/projects/{projectId}/semantic/operations")
public final class SemanticDefinitionController {
    private final TimelineProjectAuthorizationService authorization;

    public SemanticDefinitionController(TimelineProjectAuthorizationService authorization) {
        this.authorization = authorization;
    }

    @GetMapping
    public List<Description> definitions(@PathVariable String tenantId, @PathVariable String projectId) {
        authorization.requireRead(tenantId, projectId);
        return OperationDefinition.V3.ALL.stream().map(TimelineOperationWireContract::describe).toList();
    }

    /** Built-in primitives supported for authoring. Execution depends on the pinned revision and extent. */
    public record CreativeDefinition(String kind, String definitionId, String format, String operationId,
            Map<String, TimelineOperationWireContract.Field> parameters, String executionCheck,
            TransitionAuthoring transition) {}

    public record TransitionAuthoring(String label, String media, Map<String, String> defaults,
            Map<String, String> fixedParameters, List<String> constraints,
            Description create, Description update, Description delete) {}

    private static final List<String> SHARED_CUT_CONSTRAINTS = List.of(
            "Adjacent pinned media clips on one video track with forward 1× playback",
            "Positive exact duration no longer than the incoming clip",
            "The outgoing source must have post-roll for the exact duration",
            "Preview checks source coverage and compatibility with neighboring edits");

    private static final List<CreativeDefinition> CREATIVE_DEFINITIONS = List.of(
            creative("EFFECT", PictureLayer.EFFECT_KEY, "1.0", SET_PICTURE_LAYER, null),
            creative("EFFECT", BasicVideoEffect.EFFECT_KEY, BasicVideoEffect.FORMAT, SET_VIDEO_EFFECT, null),
            transition(CanonicalTransition.CROSS_DISSOLVE, CanonicalTransition.CROSS_DISSOLVE_VERSION,
                    "Cross-dissolve", Map.of(), Map.of("curve", WipeCurve.LINEAR.name()),
                    CREATE_CROSS_DISSOLVE, UPDATE_CROSS_DISSOLVE, DELETE_CROSS_DISSOLVE),
            transition(CanonicalTransition.WIPE_LEFT_TO_RIGHT, CanonicalTransition.WIPE_VERSION,
                    "Left-to-right wipe", Map.of(), Map.of("direction", HorizontalWipeDirection.LEFT_TO_RIGHT.name(), "curve", WipeCurve.LINEAR.name()),
                    CREATE_WIPE, UPDATE_WIPE, DELETE_WIPE),
            transition(CanonicalTransition.HORIZONTAL_WIPE, CanonicalTransition.HORIZONTAL_WIPE_VERSION,
                    "Horizontal wipe", Map.of("direction", HorizontalWipeDirection.LEFT_TO_RIGHT.name()), Map.of("curve", WipeCurve.LINEAR.name()),
                    CREATE_HORIZONTAL_WIPE, UPDATE_HORIZONTAL_WIPE, DELETE_HORIZONTAL_WIPE),
            transition(CanonicalTransition.VERTICAL_WIPE, CanonicalTransition.VERTICAL_WIPE_VERSION,
                    "Vertical wipe", Map.of("direction", VerticalWipeDirection.TOP_TO_BOTTOM.name()), Map.of("curve", WipeCurve.LINEAR.name()),
                    CREATE_VERTICAL_WIPE, UPDATE_VERTICAL_WIPE, DELETE_VERTICAL_WIPE),
            transition(CanonicalTransition.EASING_WIPE, CanonicalTransition.EASING_WIPE_VERSION,
                    "Wipe with easing", Map.of("direction", WipeRevealDirection.LEFT_TO_RIGHT.name(), "curve", WipeCurve.LINEAR.name()), Map.of(),
                    CREATE_EASING_WIPE, UPDATE_EASING_WIPE, DELETE_EASING_WIPE),
            transition(CanonicalTransition.HORIZONTAL_PUSH, CanonicalTransition.HORIZONTAL_PUSH_VERSION,
                    "Horizontal push", Map.of("direction", HorizontalPushDirection.LEFT.name(), "curve", WipeCurve.LINEAR.name()), Map.of(),
                    CREATE_HORIZONTAL_PUSH, UPDATE_HORIZONTAL_PUSH, DELETE_HORIZONTAL_PUSH),
            transition(CanonicalTransition.VERTICAL_PUSH, CanonicalTransition.VERTICAL_PUSH_VERSION,
                    "Vertical push", Map.of("direction", VerticalPushDirection.UP.name(), "curve", WipeCurve.LINEAR.name()), Map.of(),
                    CREATE_VERTICAL_PUSH, UPDATE_VERTICAL_PUSH, DELETE_VERTICAL_PUSH));

    @GetMapping("/creative-definitions")
    public List<CreativeDefinition> creativeDefinitions(@PathVariable String tenantId, @PathVariable String projectId) {
        authorization.requireRead(tenantId, projectId);
        return CREATIVE_DEFINITIONS;
    }

    private static CreativeDefinition transition(String id, String version, String label,
            Map<String, String> defaults, Map<String, String> fixed, OperationDefinition create,
            OperationDefinition update, OperationDefinition delete) {
        var initial = new java.util.LinkedHashMap<>(defaults);
        initial.put("duration", "1/1");
        var authoring = new TransitionAuthoring(label, "VIDEO", Map.copyOf(initial), fixed, SHARED_CUT_CONSTRAINTS,
                TimelineOperationWireContract.describe(create), TimelineOperationWireContract.describe(update),
                TimelineOperationWireContract.describe(delete));
        return creative("TRANSITION", id, version, create, authoring);
    }

    private static CreativeDefinition creative(String kind, String id, String format, OperationDefinition operation,
            TransitionAuthoring authoring) {
        var wire = TimelineOperationWireContract.describe(operation);
        return new CreativeDefinition(kind, id, format, wire.id(), wire.parameters(), "REVISION_FEASIBILITY", authoring);
    }

    @GetMapping("/batch-schema")
    public java.util.Map<String, Object> batchSchema(@PathVariable String tenantId, @PathVariable String projectId) {
        authorization.requireRead(tenantId, projectId);
        return TimelineBatchSchema.batch();
    }

    @GetMapping("/{definitionId}/{version}")
    public Description definition(@PathVariable String tenantId, @PathVariable String projectId,
            @PathVariable String definitionId, @PathVariable String version) {
        authorization.requireRead(tenantId, projectId);
        return OperationDefinition.V3.ALL.stream()
                .filter(d -> d.definitionId().value().equals(definitionId) && d.version().toString().equals(version))
                .map(TimelineOperationWireContract::describe).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Definition unavailable"));
    }
}
