package com.example.platform.creative;

import com.example.platform.timeline.canonical.*;
import com.example.platform.timeline.semantics.effect.PictureAnimation;
import com.example.platform.timeline.semantics.effect.PictureChannel;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import com.example.platform.operation.application.TimelineBatchCommand.Binding;
import com.example.platform.operation.operation.OperationDefinition;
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
        List<Binding> placements, Split split, List<Adjustment> adjustments, StoryboardAdoption storyboard) {
    public CreativeProposalDraft(String title,String refId,String baseRevisionId,String baseContentHash,List<Binding> placements,Split split,List<Adjustment> adjustments) {
        this(title,refId,baseRevisionId,baseContentHash,placements,split,adjustments,null);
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
        if (java.util.stream.Stream.of(placements,split,storyboard).filter(Objects::nonNull).count()!=1) throw invalid("Choose one edit source");
        adjustments = adjustments == null ? List.of() : List.copyOf(adjustments);
        if (adjustments.size() > 64 || (placements == null && !adjustments.isEmpty())) throw invalid("Unsupported adjustments for this source");
        if (placements != null) {
            placements = List.copyOf(placements);
            var selected = new HashSet<String>();
            for (var pin : placements) {
                if (pin.slot()==null || pin.clipId()==null || pin.clipId().isBlank() || !selected.add(pin.clipId())
                        || pin.artifactId()==null || pin.artifactId().isBlank() || pin.contentDigest()==null
                        || pin.contentDigest().isBlank() || pin.streamId()==null || pin.streamId().isBlank())
                    throw invalid("Supply distinct placements and exact source pins");
            }
            if (placements.isEmpty() || placements.size()>8 ||
                    !selected.equals(adjustments.stream().map(Adjustment::clipId).collect(java.util.stream.Collectors.toSet())))
                throw invalid("Bind exactly the placements being adjusted");
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalDelta", requiredProperties={"adjustment","defaultValue"})
    public record Delta(Adjustment adjustment, Number defaultValue) {}
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name="CreativeProposalResolved", requiredProperties={"operations","changes"})
    public record Resolved(List<TimelineOperationStep> operations, List<Delta> changes) {}

    // Derive only the requested fields from the authorized, revision-pinned document.
    List<TimelineOperationStep> authoredValues(TimelineDocument document, ObjectMapper json, boolean discover) {
        var steps = new ArrayList<TimelineOperationStep>();
        for (var pin : placements) {
            var clip = document.getTracks().stream().filter(t -> t.type() == TrackType.VIDEO)
                    .flatMap(t -> t.clips().stream()).filter(c -> "MEDIA_STREAM".equals(c.getSourceKind())
                            && pin.clipId().equals(c.getClipId().value()) && pin.artifactId().equals(c.getArtifactId())
                            && pin.contentDigest().equals(c.getContentDigest()) && pin.streamId().equals(c.getMediaStreamId()))
                    .findFirst().orElseThrow(() -> invalid("Refresh the explicit placement and source pins"));
            var target = new TimelineBatchCommand.Target(pin.clipId(),null,null,null,null);
            for (Field field : Field.values()) {
                boolean requested = adjustments.stream().anyMatch(a -> pin.clipId().equals(a.clipId()) && a.field()==field);
                if (!requested && !discover) continue;
                var definition = field == Field.POSITION_X_MICROS ? OperationDefinition.V3.SET_VIDEO_TRANSFORM
                        : OperationDefinition.V3.SET_PICTURE_CHANNELS;
                Map<String,Object> parameters;
                if (field == Field.POSITION_X_MICROS) {
                    if (!requested && (clip.getTransform()==null || clip.getTransform().pivot()==null)) continue;
                    if (clip.getTransform()==null || clip.getTransform().pivot()==null)
                        throw invalid("Select a picture with an authored pivot");
                    parameters = json.convertValue(clip.getTransform(), new TypeReference<>() {});
                } else {
                    var channels = authoredChannels(document,clip);
                    if (!requested && channels.stream().noneMatch(c -> c.property()==PictureChannel.Property.MASK_FEATHER)) continue;
                    parameters = Map.of("channels",channels.stream()
                            .map(channel -> channelParameters(channel,json)).toList());
                }
                steps.add(new TimelineOperationStep(definition.definitionId().value(),definition.version().toString(),
                        target,parameters,null));
            }
        }
        return List.copyOf(steps);
    }

    private static List<PictureChannel> authoredChannels(TimelineDocument document, TimelineClip clip) {
        return document.getAutomations().stream().filter(curve -> PictureAnimation.belongs(curve, clip.getClipId().value(),
                PictureAnimation.opacityTarget(clip))).map(curve -> PictureChannel.read(curve, clip.getStartTime()))
                .sorted(Comparator.comparing(PictureChannel::property)).toList();
    }

    private static Map<String,Object> channelParameters(PictureChannel channel, ObjectMapper json) {
        var keys = new ArrayList<Map<String,Object>>();
        for (var key : channel.keys()) {
            var fields = new TreeMap<String,Object>();
            fields.put("time", key.time().ticks()+"/"+key.time().timeScale());
            fields.put("value", key.value());
            fields.put("easing", key.easing().mode().name());
            if (key.easing().controls() != null) fields.put("controls", json.convertValue(key.easing().controls(), new TypeReference<Map<String,Object>>() {}));
            keys.add(fields);
        }
        return Map.of("property", channel.property().name(), "keys", keys);
    }

    Resolved resolve(List<TimelineOperationStep> defaults, ObjectMapper json) {
        var operations = new ArrayList<>(defaults);
        var changes = new ArrayList<Delta>();
        var seen = new HashSet<List<String>>();
        for (var change : adjustments) {
            String time = change.keyTime() == null ? "" : MediaTime.parse(change.keyTime()).toString();
            if (!seen.add(List.of(change.clipId(),change.field().name(),time))) throw invalid("Duplicate adjustment");
            String definition = change.field() == Field.POSITION_X_MICROS ? OperationDefinition.V3.SET_VIDEO_TRANSFORM.definitionId().value() : OperationDefinition.V3.SET_PICTURE_CHANNELS.definitionId().value();
            int index = -1;
            for (int i = 0; i < operations.size(); i++) {
                var step = operations.get(i);
                if (step.target().clipId().equals(change.clipId()) && definition.equals(step.definitionId())) { index = i; break; }
            }
            if (index < 0) throw invalid("No authored value for this placement and field");
            var step = operations.get(index);
            ObjectNode parameters = json.valueToTree(step.parameters());
            ObjectNode target = parameters;
            String property = "positionXMicros";
            if (change.field() == Field.MASK_FEATHER_KEY_MICROS) {
                target = null;
                for (var channel : parameters.path("channels")) {
                    if (!"MASK_FEATHER".equals(channel.path("property").asText())) continue;
                    for (var key : channel.path("keys")) {
                        if (MediaTime.parse(key.path("time").asText()).equals(MediaTime.parse(change.keyTime()))) {
                            if (target != null) throw invalid("Ambiguous feather key");
                            target = (ObjectNode) key;
                        }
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
