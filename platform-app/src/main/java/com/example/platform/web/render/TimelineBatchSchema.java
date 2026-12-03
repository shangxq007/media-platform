package com.example.platform.web.render;

import com.example.platform.timeline.semantics.effect.PictureChannel;
import com.example.platform.timeline.semantics.effect.IntervalEasing;
import com.example.platform.fonttext.typography.SubtitleBlockLayout;
import com.example.platform.operation.application.TimelineOperationWireContract;
import com.example.platform.operation.application.TimelineBatchCommand;
import com.example.platform.operation.batch.OperationBatchRequest;
import com.example.platform.operation.batch.ProposalBasis;
import com.example.platform.operation.batch.DetectedSplitFramePair;
import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.timeline.canonical.CompositionAspectRatio;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Public JSON Schema built from the same definition and wire field contracts used at admission. */
public final class TimelineBatchSchema {
    private TimelineBatchSchema() {}

    private static final Map<String, Object> STRING = Map.of("type", "string");
    private static final Map<String, Object> ID = Map.of("type", "string", "minLength", 1);
    private static final Map<String, Object> SOURCE_ID = Map.of("type", "string", "minLength", 1, "maxLength",
            com.example.platform.operation.operation.OperationParameters.SourceStreamInput.MAX_ID_LENGTH);
    private static final Map<String, Object> HASH = Map.of("type", "string", "pattern", "^[0-9a-f]{64}$");
    private static final Map<String, Object> POSITIVE = Map.of("type", "integer", "minimum", 1, "maximum", Integer.MAX_VALUE);
    private static final Map<String, Object> ASPECT = object(Map.of("format", literal(CompositionAspectRatio.FORMAT),
            "numerator", POSITIVE, "denominator", POSITIVE), List.of("format", "numerator", "denominator"));

    public static Map<String, Object> batch() {
        var alternatives = OperationDefinition.V3.ALL.stream()
                .filter(def -> TimelineOperationWireContract.describe(def).invocationModes().contains("APPLY"))
                .map(TimelineBatchSchema::step).toList();
        return object(Map.of("batchId", Map.of("type", "string", "pattern", "^[A-Za-z0-9._:-]{1,64}$"),
                "expectedShotLabelVersion", Map.of("type", "integer", "minimum", 1, "maximum", Integer.MAX_VALUE),
                "refId", Map.of("type", "string", "pattern", "^"
                        + com.example.platform.timeline.revisioncommand.RevisionRef.EDITING_REF_PATTERN + "$"),
                "baseRevisionId", Map.of("type", "string", "minLength", 1, "maxLength", 64),
                "baseContentHash", Map.of("type", "string", "pattern", "^" + TimelineBatchCommand.TIMELINE_DIGEST + "$"), "message", Map.of("type", "string", "maxLength", OperationBatchRequest.MAX_MESSAGE_LENGTH),
                "proposalBasis", Map.of("type", "array", "minItems", 1, "maxItems", OperationBatchRequest.MAX_STEPS,
                        "items", proposalBasis()),
                "operations", Map.of("type", "array", "minItems", 1, "maxItems", OperationBatchRequest.MAX_STEPS,
                        "items", Map.of("oneOf", alternatives),
                        "if", Map.of("contains", Map.of("properties", Map.of("definitionId", literal(
                                OperationDefinition.V3.RESTORE_REVISION.definitionId().value())))),
                        "then", Map.of("maxItems", 1))), List.of("batchId", "baseRevisionId", "baseContentHash", "operations"));
    }

    private static Map<String, Object> proposalBasis() {
        var reference = object(Map.of("id", Map.of("type", "string", "pattern", "^" + ProposalBasis.ID_PATTERN + "$"),
                "version", POSITIVE, "digest", HASH), List.of("id", "version", "digest"));
        var pts = pattern(DetectedSplitFramePair.PTS_PATTERN);
        var time = pattern(DetectedSplitFramePair.RATIONAL_PATTERN);
        var sourceId = pattern(DetectedSplitFramePair.ID_PATTERN);
        var pair = object(Map.ofEntries(Map.entry("format", literal(DetectedSplitFramePair.FORMAT)),
                Map.entry("artifactId", sourceId), Map.entry("contentDigest", HASH), Map.entry("streamId", sourceId),
                Map.entry("sourceStart", time), Map.entry("sourceEnd", time), Map.entry("playbackOrigin", time),
                Map.entry("timeBase", time), Map.entry("boundaryPts", pts), Map.entry("beforePts", pts), Map.entry("afterPts", pts)),
                DetectedSplitFramePair.FIELDS);
        return object(Map.of("stepIndex", integerRange(0, OperationBatchRequest.MAX_STEPS - 1),
                "source", Map.of("type", "string", "enum", java.util.Arrays.stream(ProposalBasis.Source.values()).map(Enum::name).toList()),
                "labelOrigin", Map.of("type", "string", "enum", java.util.Arrays.stream(ProposalBasis.LabelOrigin.values()).map(Enum::name).toList()),
                "savedLabelVersion", POSITIVE, "observationDigest", HASH, "template", reference, "policy", reference, "framePair", pair),
                List.of("stepIndex", "source", "labelOrigin"));
    }

    private static Map<String, Object> pattern(String value) {
        return Map.of("type", "string", "pattern", "^" + value + "$");
    }

    public static Map<String, Object> step(OperationDefinition definition) {
        var wire = TimelineOperationWireContract.describe(definition);
        var fields = new LinkedHashMap<String, Object>();
        var required = new ArrayList<>(List.of("definitionId"));
        fields.put("definitionId", literal(wire.id()));
        fields.put("version", literal(wire.version()));
        var parameters = new LinkedHashMap<String, Object>();
        var requiredParameters = new ArrayList<String>();
        wire.parameters().entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            String name = entry.getKey();
            var field = entry.getValue();
            parameters.put(name, definition.targetKind() == OperationDefinition.TargetKind.TEXT
                            ? com.example.platform.operation.application.TextParameterSchema.field(definition, name)
                            : field.allowedValues().isEmpty() ? parameterType(field.type())
                                    : Map.of("type", field.type(), "enum", field.allowedValues()));
            if (definition.equals(OperationDefinition.V1.CREATE_GROUP) && name.equals("members")) {
                parameters.put(name, Map.of("type", "array", "items", ID, "minItems", definition.minCardinality(), "uniqueItems", true));
            }
            if (field.required()) requiredParameters.add(name);
        });
        if (definition.equals(OperationDefinition.V3.SET_VIDEO_TRANSFORM)) {
            var legacy = new LinkedHashMap<>(parameters);
            legacy.remove("pivot");
            legacy.put("format", literal(VideoTransform.FORMAT));
            var spatial = new LinkedHashMap<>(parameters);
            spatial.put("format", literal(VideoTransform.PIVOT_FORMAT));
            var requiredSpatial = new ArrayList<>(requiredParameters);
            requiredSpatial.add("pivot");
            fields.put("parameters", Map.of("oneOf", List.of(object(legacy, requiredParameters), object(spatial, requiredSpatial))));
        } else {
            fields.put("parameters", object(parameters, requiredParameters));
        }
        if (!requiredParameters.isEmpty()) required.add("parameters");
        var target = definition.equals(OperationDefinition.V1.CREATE_GROUP) ? null : target(wire.target(), wire.maxCardinality());
        if (target != null) {
            fields.put("target", target);
            required.add("target");
        }
        if (!wire.inputKinds().isEmpty()) fields.put("input", object(
                Map.of("artifactId", SOURCE_ID, "contentDigest", HASH, "streamId", SOURCE_ID), List.of("artifactId", "contentDigest", "streamId")));
        return object(fields, required);
    }

    private static Map<String, Object> target(String kind, int max) {
        return switch (kind) {
            case "GROUP" -> identity("groupId");
            case "SYNC" -> identity("syncIdentityKey");
            case "TRANSITION" -> identity("transitionId");
            case "TEXT_ELEMENT" -> identity("textElementId");
            case "AUDIO" -> object(Map.of("audioTrackId", ID, "clipId", ID), List.of("audioTrackId", "clipId"));
            case "CLIP_SCOPE" -> Map.of("oneOf", List.of(identity("clipId"), object(Map.of("clipIds",
                    Map.of("type", "array", "items", ID, "minItems", 1, "maxItems", max, "uniqueItems", true)), List.of("clipIds"))));
            default -> null;
        };
    }

    private static Map<String, Object> cueAnimation() {
        var length = Map.<String, Object>of("type", "string", "pattern", "^" +
                com.example.platform.timeline.canonical.SubtitleCueAnimation.POSITIVE_RATIONAL + "$");
        var fields = Map.<String, Object>of(
                "format", literal(com.example.platform.timeline.canonical.SubtitleCueAnimation.FORMAT),
                "entrance", Map.of("enum", java.util.Arrays.stream(com.example.platform.timeline.canonical.SubtitleCueAnimation.Entrance.values())
                        .map(Enum::name).toList()),
                "entranceDuration", length,
                "exit", Map.of("enum", java.util.Arrays.stream(com.example.platform.timeline.canonical.SubtitleCueAnimation.Exit.values())
                        .map(Enum::name).toList()),
                "exitDuration", length);
        var schema = new java.util.LinkedHashMap<>(object(fields, List.of("format", "entrance", "exit")));
        schema.put("description", "Edit whole-cue animation on a saved cue. Omit to preserve; choose NONE for both edges to clear. "
                + "Active durations are positive exact seconds, and their sum may not exceed the half-open cue interval.");
        schema.put("x-slide-y-micros", com.example.platform.timeline.canonical.SubtitleCueAnimation.SLIDE_HEIGHT_MICROS);
        // Require an active edge's duration and prohibit a duration on an inactive edge.
        var conditions = List.of("entrance", "exit").stream().map(side -> Map.of(
                "if", Map.of("properties", Map.of(side, literal("NONE"))),
                "then", Map.of("not", Map.of("required", List.of(side + "Duration"))),
                "else", Map.of("required", List.of(side + "Duration")))).toList();
        schema.put("allOf", conditions);
        return schema;
    }

    private static Map<String, Object> photoEasing() {
        return Map.of("type", "string", "enum",
                java.util.Arrays.stream(com.example.platform.timeline.semantics.effect.PhotoKeyframeEasing.values())
                        .map(Enum::name).toList());
    }

    private static Map<String, Object> parameterType(String type) {
        return switch (type) {
            case "source-shape-mask" -> {
                var center = Map.of("type", "integer", "minimum", -16_000_000, "maximum", 16_000_000);
                var size = Map.of("type", "integer", "minimum", 1, "maximum", 16_000_000);
                var full = object(Map.of("shape", Map.of("type", "string", "enum", List.of("RECTANGLE", "ELLIPSE")),
                        "centerXMicros", center, "centerYMicros", center, "widthMicros", size, "heightMicros", size,
                        "angleMicroDegrees", Map.of("type", "integer", "minimum", -3_600_000_000L, "maximum", 3_600_000_000L),
                        "featherMicros", Map.of("type", "integer", "minimum", 0, "maximum", 500_000), "inverted", Map.of("type", "boolean")),
                        List.of("shape", "centerXMicros", "centerYMicros", "widthMicros", "heightMicros", "angleMicroDegrees", "featherMicros", "inverted"));
                yield Map.of("oneOf", List.of(object(Map.of("shape", Map.of("type", "string", "enum", List.of("NONE"))),
                        List.of("shape")), full));
            }
            case "spatial-pivot" -> object(Map.of("xMicros", Map.of("type", "integer", "minimum", 0, "maximum", VideoTransform.UNIT),
                    "yMicros", Map.of("type", "integer", "minimum", 0, "maximum", VideoTransform.UNIT),
                    "mirrorX", Map.of("type", "boolean"), "mirrorY", Map.of("type", "boolean")),
                    List.of("xMicros", "yMicros", "mirrorX", "mirrorY"));
            case "integer", "number", "boolean", "string" -> Map.of("type", type);
            case "composition-aspect-rational-v1" -> ASPECT;
            case "revision-id" -> Map.of("type", "string", "pattern", "^"
                    + com.example.platform.operation.operation.OperationParameters.RestoreRevisionParameters.SOURCE_REVISION_ID_PATTERN + "$");
            case "audio-fade-duration" -> Map.of("type", "string",
                    "pattern", "^" + com.example.platform.timeline.semantics.effect.ClipAudioFades.TIME_PATTERN + "$",
                    "description", "Exact clip-relative duration in seconds. Omit to preserve; send 0 to clear.");
            case "cue-time" -> Map.of("type","string","pattern","^(?:0|[0-9]{1,19}/[1-9][0-9]{0,18})$");
            case "cue-font" -> Map.of("type", "string", "pattern", "^"
                    + com.example.platform.fonttext.typography.SubtitleBlockLayout.PROFILE_ID_PATTERN + "$");
            case "cue-font-runs" -> Map.of("type", "array", "maxItems", com.example.platform.fonttext.typography.SubtitleFontRun.MAX_RUNS,
                    "items", object(Map.of("start", integerRange(0,383), "end", integerRange(1,384),
                            "fontProfile", parameterType("cue-font")), List.of("start","end","fontProfile")));
            case "cue-selected-text-fade" -> Map.of("description", "Omit to preserve, supply an object to set, or send null to clear.",
                    "oneOf", List.of(Map.of("type", "null"), object(Map.of(
                    "start", integerRange(0,383), "end", integerRange(1,384), "time", parameterType("cue-time"),
                    "duration", Map.of("type", "string", "pattern", "^[1-9][0-9]{0,18}/[1-9][0-9]{0,18}$")),
                    List.of("start","end","time","duration"))));
            case "cue-animation" -> cueAnimation();
            case "cue-decoration" -> Map.of("description", "Omit to preserve, supply a complete configuration, or send null to remove.",
                    "oneOf", List.of(Map.of("type", "null"), object(Map.of(
                            "assetId", Map.of("type", "string", "maxLength", SubtitleBlockLayout.MAX_DECORATION_ID_LENGTH,
                                    "pattern", "^" + SubtitleBlockLayout.DECORATION_ID_PATTERN + "$(?![\\s\\S])",
                                    "description", "Versioned asset ID from the published subtitle decoration catalog."),
                            "placement", literal(SubtitleBlockLayout.DECORATION_PLACEMENT),
                            "enabled", parameterType("boolean"), "start", parameterType("cue-time"), "end", parameterType("cue-time")),
                            List.of("assetId","placement","enabled","start","end"))));
            case "cue-width" -> integerRange(40,304);
            case "cue-font-size" -> integerRange(12,44);
            case "cue-key-array" -> Map.of("type","array","maxItems",16,
                    "not", Map.of("minItems",1,"maxItems",1),
                    "items", object(Map.of("time",parameterType("cue-time"),
                            "xMicros",integerRange(-16000000,16000000), "yMicros",integerRange(-16000000,16000000),
                            "opacityMicros",integerRange(0,1000000)), List.of("time","xMicros","yMicros","opacityMicros")));
            case "opacity-interior-array" -> Map.of("type", "array", "maxItems",
                    com.example.platform.timeline.semantics.effect.OpacityKeys.MAX_KEYS - 2,
                    "items", object(Map.of("time", parameterType("cue-time"),
                            "value", Map.of("type", "number", "minimum", 0, "maximum", 1)), List.of("time", "value")));
            case "gain-key-array" -> {
                var frame = object(Map.of("time", Map.of("type", "string", "pattern", "^[0-9]{1,19}/[1-9][0-9]{0,18}$"),
                        "multiplierMicros", Map.of("type", "integer", "minimum", 0, "maximum",
                                com.example.platform.timeline.semantics.effect.GainKeys.MAX_MULTIPLIER)),
                        List.of("time", "multiplierMicros"));
                yield Map.of("type", "array", "items", frame, "maxItems",
                        com.example.platform.timeline.semantics.effect.GainKeys.MAX_KEYS,
                        "not", Map.of("minItems", 1, "maxItems", 1));
            }
            case "picture-channel-array" -> {
                var coordinate = Map.of("type", "integer", "minimum", 0, "maximum", 1_000_000);
                var controls = object(Map.of("x1", coordinate, "y1", coordinate, "x2", coordinate, "y2", coordinate),
                        List.of("x1", "y1", "x2", "y2"));
                var key = object(Map.of("time", Map.of("type", "string", "pattern", "^[0-9]{1,19}/[1-9][0-9]{0,18}$"),
                        "value", Map.of("type", "number"), "easing", Map.of("type", "string", "enum", IntervalEasing.Mode.values()),
                        "controls", controls), List.of("time", "value"));
                var channel = object(Map.of("property", Map.of("type", "string", "enum", PictureChannel.Property.values()),
                        "keys", Map.of("type", "array", "items", key, "maxItems", PictureChannel.MAX_KEYS)), List.of("property", "keys"));
                yield Map.of("type", "array", "items", channel, "minItems", 1, "maxItems", PictureChannel.Property.values().length);
            }
            case "scale-key-array" -> {
                var frame = object(Map.of("easing", photoEasing(), "time", Map.of("type", "string", "pattern", "^[0-9]{1,19}/[1-9][0-9]{0,18}$"),
                        "multiplierMicros", Map.of("type", "integer", "minimum", 1, "maximum",
                                com.example.platform.timeline.semantics.effect.ScaleKeys.MAX_MULTIPLIER)),
                        List.of("time", "multiplierMicros"));
                yield Map.of("type", "array", "items", frame, "maxItems",
                        com.example.platform.timeline.semantics.effect.ScaleKeys.MAX_KEYS,
                        "not", Map.of("minItems", 1, "maxItems", 1));
            }
            case "position-key-array" -> {
                int limit = com.example.platform.timeline.semantics.effect.PositionKeys.LIMIT;
                int count = com.example.platform.timeline.semantics.effect.PositionKeys.MAX_KEYS;
                var axis = Map.of("type", (Object) "integer", "minimum", -limit, "maximum", limit);
                var frame = object(Map.of("easing", photoEasing(), "time", Map.of("type", "string", "pattern", "^[0-9]+/[1-9][0-9]*$"),
                        "xMicros", axis, "yMicros", axis), List.of("time", "xMicros", "yMicros"));
                yield Map.of("type", "array", "items", frame, "maxItems", count,
                        "not", Map.of("minItems", 1, "maxItems", 1));
            }
            case "single-clip-id-array" -> Map.of("type", "array", "items", ID, "minItems", 1, "maxItems", 1, "uniqueItems", true);
            case "paste-clip-id-array" -> Map.of("type", "array", "items", ID,
                    "minItems", 1, "maxItems", com.example.platform.operation.operation.OperationParameters.PasteClipsParameters.MAX_CLIPS, "uniqueItems", true);
            case "string-array" -> Map.of("type", "array", "items", ID);
            case "alignment-attribute-array" -> Map.of("type", "array", "items", Map.of("oneOf", List.of(
                    attribute("TEXT", STRING), attribute("NUMBER", Map.of("type", "integer")),
                    attribute("BOOLEAN", Map.of("type", "boolean")))));
            default -> throw new IllegalArgumentException("Unsupported wire parameter type " + type);
        };
    }

    private static Map<String, Object> integerRange(int min, int max) {
        return Map.of("type","integer","minimum",min,"maximum",max);
    }

    private static Map<String, Object> attribute(String kind, Map<String, Object> value) {
        return object(Map.of("kind", literal(kind), "tag", ID, "value", value), List.of("kind", "tag", "value"));
    }

    private static Map<String, Object> literal(String value) {
        return Map.of("type", "string", "enum", List.of(value));
    }

    private static Map<String, Object> identity(String key) {
        return object(Map.of(key, ID), List.of(key));
    }

    private static Map<String, Object> object(Map<String, ?> properties, List<String> required) {
        var schema = new LinkedHashMap<String, Object>();
        schema.put("type", "object");
        schema.put("properties", properties);
        schema.put("additionalProperties", false);
        if (!required.isEmpty()) schema.put("required", required.stream().sorted().toList());
        return Map.copyOf(schema);
    }
}
