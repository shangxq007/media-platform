package com.example.platform.creative;

import com.example.platform.artifact.contract.CreativeAsset;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import com.example.platform.operation.application.CreativeRecipeDefinition.Binding;
import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.operation.application.TimelineOperationStep;
import com.example.platform.shared.time.MediaTime;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

/** Portable editing intent. Patches address typed fields on explicit placements, never arbitrary JSON paths. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(requiredProperties={"title","refId","baseRevisionId","baseContentHash"})
public record CreativeProposalDraft(String title, String refId, String baseRevisionId, String baseContentHash,
        RecipeUse recipe, Split split, List<Adjustment> adjustments, StoryboardAdoption storyboard) {
    public CreativeProposalDraft(String title,String refId,String baseRevisionId,String baseContentHash,RecipeUse recipe,Split split,List<Adjustment> adjustments) {
        this(title,refId,baseRevisionId,baseContentHash,recipe,split,adjustments,null);
    }
    private static final ObjectMapper INPUT = com.fasterxml.jackson.databind.json.JsonMapper.builder()
            .enable(com.fasterxml.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
                    com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(com.fasterxml.jackson.databind.DeserializationFeature.ACCEPT_FLOAT_AS_INT,
                    com.fasterxml.jackson.databind.DeserializationFeature.ACCEPT_EMPTY_ARRAY_AS_NULL_OBJECT)
            .disable(com.fasterxml.jackson.databind.MapperFeature.ALLOW_COERCION_OF_SCALARS).build();

    public static CameraLibrary.Definition decodeCamera(String body) {
        try {
            return INPUT.readValue(body,CameraLibrary.Definition.class);
        } catch (com.fasterxml.jackson.databind.JsonMappingException invalid) {
            String field=invalid.getPath().stream().map(ref -> ref.getFieldName()!=null ? ref.getFieldName() : "["+ref.getIndex()+"]")
                    .collect(java.util.stream.Collectors.joining("."));
            String detail=invalid.getCause() instanceof IllegalArgumentException cause ? cause.getMessage() : "Missing, unknown or invalid field";
            throw new IllegalArgumentException((field.isEmpty()?"definition":field)+": "+detail);
        } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
            throw new IllegalArgumentException("definition must be one JSON object");
        }
    }
    public static <T> T decode(String body,Class<T> type) {
        try {
            T parsed=INPUT.readValue(body,type);
            if (parsed==null) throw invalid("Supply a proposal request");
            return parsed;
        } catch (com.fasterxml.jackson.core.JsonProcessingException malformed) {
            throw invalid("Invalid proposal fields or value types");
        }
    }
    public enum Origin { MANUAL, PAGE_AI, MCP, HTTP }
    public enum Field { POSITION_X_MICROS, MASK_FEATHER_KEY_MICROS }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record TemplateSource(CreativeAsset.Pin pin, String workflowId, int workflowVersion,
                                 String workflowDigest) {
        public TemplateSource {
            Objects.requireNonNull(pin);
            if (workflowId == null || workflowId.isBlank() || workflowVersion < 1 || workflowDigest == null
                    || workflowDigest.isBlank()) throw invalid("Incomplete workflow template reference");
        }
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalRecipeUse", requiredProperties={"recipeId","version","contentDigest","bindings"})
    public record RecipeUse(String recipeId, int version, String contentDigest, List<Binding> bindings,
                            TemplateSource template) {
        public RecipeUse(String recipeId, int version, String contentDigest, List<Binding> bindings) {
            this(recipeId, version, contentDigest, bindings, null);
        }
        public RecipeUse {
            if (recipeId == null || recipeId.isBlank() || version < 1 || contentDigest == null || !contentDigest.matches("[0-9a-f]{64}")
                    || bindings == null || bindings.isEmpty() || bindings.size() > 8) throw invalid("Incomplete recipe version or bindings");
            bindings = List.copyOf(bindings);
        }
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalSplit", requiredProperties={"placement","timelineTime"})
    public record Split(Binding placement, String timelineTime, SplitSource suggestion) {
        public Split(Binding placement, String timelineTime) { this(placement,timelineTime,null); }
        public Split {
            if (placement == null || timelineTime == null) throw invalid("Select a picture and an exact timeline time");
            MediaTime.parse(timelineTime);
        }
    }
    /** Descriptive provenance only. Never used to choose an operation, authorize or approve it. */
    @Schema(name="CreativeSplitSource", requiredProperties={"promptDigest","temperature","tokenLimit","fromVersion","proposedTime"})
    public record SplitSource(String promptDigest, int temperature, int tokenLimit, int fromVersion, String proposedTime) {
        public SplitSource {
            if (promptDigest==null || !promptDigest.matches("[0-9a-f]{64}") || temperature!=0 || tokenLimit!=1500
                    || fromVersion<0 || proposedTime==null) throw invalid("Invalid split suggestion source");
            MediaTime.parse(proposedTime);
        }
    }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalAdjustment", requiredProperties={"clipId","field","value"})
    public record Adjustment(String clipId, Field field, String keyTime, @com.fasterxml.jackson.annotation.JsonProperty(required=true) int value) {
        public Adjustment {
            if (clipId == null || clipId.isBlank() || field == null) throw invalid("Select a placement and field");
            if (field == Field.POSITION_X_MICROS) {
                if (keyTime != null || value < -16000000 || value > 16000000) throw invalid("Invalid composition X in micros");
            } else {
                if (keyTime == null || value < 0 || value > 500000) throw invalid("Select an existing feather key and a value in [0,500000] source micros");
                MediaTime.parse(keyTime);
            }
        }
    }
    public CreativeProposalDraft {
        if (title == null || title.isBlank() || title.length() > 120 || !"main".equals(refId)
                || baseRevisionId == null || baseRevisionId.isBlank() || baseContentHash == null
                || !baseContentHash.matches(TimelineBatchCommand.TIMELINE_DIGEST)) throw invalid("Supply title, main ref and exact timeline basis");
        if (java.util.stream.Stream.of(recipe,split,storyboard).filter(Objects::nonNull).count()!=1) throw invalid("Choose one edit source");
        adjustments = adjustments == null ? List.of() : List.copyOf(adjustments);
        if (adjustments.size() > 64 || (recipe == null && !adjustments.isEmpty())) throw invalid("Unsupported adjustments for this source");
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalDelta", requiredProperties={"adjustment","defaultValue"})
    public record Delta(Adjustment adjustment, Number defaultValue) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalResolved", requiredProperties={"operations","changes"})
    public record Resolved(List<TimelineOperationStep> operations, List<Delta> changes) {}

    Resolved resolve(List<TimelineOperationStep> defaults, ObjectMapper json) {
        var operations = new ArrayList<>(defaults);
        var changes = new ArrayList<Delta>();
        var seen = new HashSet<List<String>>();
        for (var change : adjustments) {
            String time = change.keyTime() == null ? "" : MediaTime.parse(change.keyTime()).toString();
            if (!seen.add(List.of(change.clipId(),change.field().name(),time))) throw invalid("Duplicate adjustment");
            String definition = change.field() == Field.POSITION_X_MICROS ? com.example.platform.operation.application.CreativeRecipeDefinition.Primitive.TRANSFORM.definition.definitionId().value() : com.example.platform.operation.application.CreativeRecipeDefinition.Primitive.CHANNELS.definition.definitionId().value();
            int index = -1;
            for (int i = 0; i < operations.size(); i++) {
                var step = operations.get(i);
                if (step.target().clipId().equals(change.clipId()) && definition.equals(step.definitionId())) { index = i; break; }
            }
            if (index < 0) throw invalid("The bound recipe does not edit this placement and field");
            var step = operations.get(index);
            ObjectNode parameters = json.valueToTree(step.parameters());
            ObjectNode target = parameters;
            String property = "positionXMicros";
            if (change.field() == Field.MASK_FEATHER_KEY_MICROS) {
                target = null;
                for (var channel : parameters.path("channels")) {
                    if (!"MASK_FEATHER".equals(channel.path("property").asText())) continue;
                    for (var key : channel.path("keys")) {
                        if (MediaTime.parse(key.path("time").asText()).equals(MediaTime.parse(change.keyTime()))) target = (ObjectNode) key;
                    }
                }
                property = "value";
            }
            if (target == null || !target.path(property).isNumber()) throw invalid("Select an existing authored value or exact key time");
            changes.add(new Delta(change, target.get(property).numberValue()));
            target.put(property,change.value());
            operations.set(index,new TimelineOperationStep(step.definitionId(),step.version(),step.target(),
                    json.convertValue(parameters,new TypeReference<Map<String,Object>>() {}),step.input()));
        }
        return new Resolved(List.copyOf(operations),List.copyOf(changes));
    }
    private static IllegalArgumentException invalid(String message) { return new IllegalArgumentException(message); }
}
