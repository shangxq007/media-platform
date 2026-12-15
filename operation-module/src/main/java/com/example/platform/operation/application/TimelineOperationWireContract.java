package com.example.platform.operation.application;

import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.timeline.canonicalmodel.HorizontalWipeDirection;
import com.example.platform.timeline.canonicalmodel.VerticalWipeDirection;
import com.example.platform.timeline.canonicalmodel.HorizontalPushDirection;
import com.example.platform.timeline.canonicalmodel.VerticalPushDirection;
import com.example.platform.timeline.canonicalmodel.WipeCurve;
import com.example.platform.timeline.canonicalmodel.WipeRevealDirection;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Projection of the code-owned definitions onto the Timeline batch transport. */
public final class TimelineOperationWireContract {
    private TimelineOperationWireContract() {}

    public record Description(String id, String version, String lifecycle, String target,
            int minCardinality, int maxCardinality, String applicability, List<String> invocationModes,
            Map<String, Field> parameters, List<String> inputKinds, String atomicity, ResultContract result, String purpose, Map<String, String> permissions,
            String versionPolicy, List<String> validation) {}

    public record Field(String type, boolean required, @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> allowedValues) {
        public Field(String type, boolean required) {
            this(type, required, List.of());
        }
    }
    public record ResultContract(List<String> outcomes, String revisionIdentity, String contentIdentity) {}

    public static Description describe(OperationDefinition definition) {
        String id = definition.definitionId().value();
        var fields = new LinkedHashMap<String, Field>();
        boolean batch = true;
        switch (id) {
            case "timeline.clip.slide" -> {
                fields(fields, "revision-id", "trackId", "leftClipId", "middleClipId", "rightClipId");
                fields(fields, "string", "offset");
            }
            case "timeline.clip.picture-source.replace" -> fields(fields, "string", "fromArtifactId", "fromContentDigest",
                    "fromStreamId", "artifactId", "contentDigest", "mediaStreamId", "sourceStart");
            case "timeline.clip.shot-rendition.replace" -> {
                fields(fields, "string", "shotVersion", "fromArtifactId",
                    "fromContentDigest", "fromStreamId", "artifactId", "contentDigest", "mediaStreamId");
                fields.put("deliveryRunId", new Field("string", false));
                fields.put("sourceOrigin", new Field("string", false));
                fields.put("targetShotVersion", new Field("string", false));
            }
            case "timeline.clip.voiceover.replace" -> fields(fields, "string", "artifactId", "contentDigest", "mediaStreamId", "sourceStart");
            case "timeline.clip.slip" -> fields(fields, "string", "offset");
            case "timeline.clip.roll" -> {
                fields(fields, "revision-id", "trackId", "leftClipId", "rightClipId");
                fields(fields, "string", "cutTime");
            }
            case "timeline.clip.paste", "timeline.clip.ripple-insert" -> {
                fields(fields, "revision-id", "trackId");
                fields(fields, "string", "timelineStart");
                fields(fields, id.equals("timeline.clip.ripple-insert") ? "single-clip-id-array" : "paste-clip-id-array", "sourceClipIds", "newClipIds");
            }
            case "timeline.revision.restore" -> fields(fields, "revision-id", "sourceRevisionId");
            case "timeline.initialize", "timeline.import" -> batch = false;
            case "timeline.track.add" -> {
                fields(fields, "string", "trackId");
                fields.put("trackType", new Field("string", true, List.of("VIDEO", "AUDIO")));
            }
            case "timeline.media-clip.add" -> {
                fields(fields, "string", "trackId", "clipId", "mediaAssetId", "mediaStreamId", "artifactId",
                        "contentDigest", "sourceStart", "sourceEnd", "timelineStart", "timelineEnd");
                fields(fields, "integer", "rateNumerator", "rateDenominator");
                fields.put("direction", new Field("string", false));
            }
            case "timeline.move", "timeline.clip.relocate" -> {
                fields(fields, "string", "delta");
                fields(fields, "boolean", "absolute");
                if (id.equals("timeline.clip.relocate")) fields(fields, "string", "destinationTrackId");
            }
            case "timeline.trim" -> fields(fields, "string", "edge", "delta");
            case "timeline.clip.split" -> fields(fields, "string", "rightClipId", "splitTimelineTime");
            case "timeline.composition.aspect.set" -> fields(fields, "composition-aspect-rational-v1", "aspectRatio");
            case "timeline.subtitle.cue.set" -> {
                fields(fields, "string", "cueId", "text");
                fields(fields, "cue-time", "start", "end");
                fields.put("fontProfile", new Field("cue-font", false));
                fields.put("fontRuns", new Field("cue-font-runs", false));
                fields.put("selectedTextFade", new Field("cue-selected-text-fade", false));
                fields.put("decoration", new Field("cue-decoration", false));
                fields.put("animation", new Field("cue-animation", false));
                fields(fields, "cue-width", "width");
                fields(fields, "cue-font-size", "fontSize");
                fields(fields, "cue-key-array", "keys");
            }
            case "timeline.subtitle.cue.remove" -> fields(fields, "string", "cueId");
            case "timeline.clip.audio-fades.set" -> {
                fields.put("fadeIn", new Field("audio-fade-duration", false));
                fields.put("fadeOut", new Field("audio-fade-duration", false));
            }
            case "timeline.clip.gain.keyframes.set" -> fields(fields, "gain-key-array", "keys");
            case "timeline.clip.picture-channels.set" -> fields(fields, "picture-channel-array", "channels");
            case "timeline.clip.scale.keyframes.set" -> fields(fields, "scale-key-array", "keys");
            case "timeline.clip.position.keyframes.set" -> fields(fields, "position-key-array", "keys");
            case "timeline.clip.opacity.keyframes.set" -> {
                fields(fields, "string", "firstTime", "lastTime");
                fields(fields, "number", "firstValue", "lastValue");
                fields.put("interiorKeys", new Field("opacity-interior-array", false));
            }
            case "timeline.clip.transform.set" -> {
                fields.put("format", new Field("string", true, List.of(
                        com.example.platform.timeline.semantics.effect.VideoTransform.FORMAT,
                        com.example.platform.timeline.semantics.effect.VideoTransform.PIVOT_FORMAT)));
                fields.put("pivot", new Field("spatial-pivot", false));
                fields(fields, "integer", "positionXMicros", "positionYMicros", "scaleXMicros", "scaleYMicros",
                        "rotationMicroDegrees", "cropLeftMicros", "cropRightMicros", "cropTopMicros",
                        "cropBottomMicros", "opacityMicros");
            }
            case "timeline.clip.picture-layer.set" -> {
                fields.put("mask", new Field("source-shape-mask", false));
                fields.put("blend", new Field("string", false, List.of("NORMAL", "MULTIPLY", "SCREEN")));
                fields.put("acceptMaskRemoval", new Field("boolean", false));
            }
            case "timeline.clip.mask.set" -> {
                fields(fields, "string", "firstTime", "lastTime");
                fields(fields, "integer", "firstEdgeMicros", "lastEdgeMicros");
                fields.put("featherWidthMicros", new Field("integer", false));
            }
            case "timeline.clip.effect.set" -> {
                fields(fields, "number", "brightness", "contrast", "saturation", "fadeInSeconds", "fadeOutSeconds");
                fields(fields, "boolean", "grayscale", "enabled");
                fields.put("blurRadiusPixels", new Field("integer", false));
            }
            case "timeline.transition.cross-dissolve.create", "timeline.transition.audio-crossfade.create", "timeline.transition.wipe-left-to-right.create" -> fields(fields, "string", "transitionId", "duration", "incomingClipId");
            case "timeline.transition.cross-dissolve.update", "timeline.transition.audio-crossfade.update", "timeline.transition.wipe-left-to-right.update" -> fields(fields, "string", "duration");
            case "timeline.transition.horizontal-wipe.create" -> {
                fields(fields, "string", "transitionId", "duration", "incomingClipId");
                fields.put("direction", new Field("string", true, HorizontalWipeDirection.wireValues()));
            }
            case "timeline.transition.horizontal-wipe.update" -> {
                fields.put("duration", new Field("string", false));
                fields.put("direction", new Field("string", true, HorizontalWipeDirection.wireValues()));
            }
            case "timeline.transition.vertical-wipe.create" -> {
                fields(fields, "string", "transitionId", "duration", "incomingClipId");
                fields.put("direction", new Field("string", true, VerticalWipeDirection.wireValues()));
            }
            case "timeline.transition.vertical-wipe.update" -> {
                fields.put("duration", new Field("string", false));
                fields.put("direction", new Field("string", true, VerticalWipeDirection.wireValues()));
            }
            case "timeline.transition.wipe-easing.create" -> {
                fields(fields, "string", "transitionId", "duration", "incomingClipId");
                fields.put("direction", new Field("string", true, WipeRevealDirection.wireValues()));
                fields.put("curve", new Field("string", true, WipeCurve.wireValues()));
            }
            case "timeline.transition.wipe-easing.update" -> {
                fields.put("duration", new Field("string", false));
                fields.put("direction", new Field("string", false, WipeRevealDirection.wireValues()));
                fields.put("curve", new Field("string", true, WipeCurve.wireValues()));
            }
            case "timeline.transition.horizontal-push.create", "timeline.transition.horizontal-push.update",
                    "timeline.transition.vertical-push.create", "timeline.transition.vertical-push.update" -> {
                if (id.endsWith(".create")) fields(fields, "string", "transitionId", "incomingClipId");
                fields(fields, "string", "duration");
                fields.put("direction", new Field("string", true, id.startsWith("timeline.transition.vertical-push.")
                        ? VerticalPushDirection.wireValues() : HorizontalPushDirection.wireValues()));
                fields.put("curve", new Field("string", true, WipeCurve.wireValues()));
            }
            case "timeline.transition.vertical-push.delete", "timeline.transition.horizontal-push.delete", "timeline.transition.wipe-easing.delete", "timeline.transition.vertical-wipe.delete", "timeline.transition.horizontal-wipe.delete", "timeline.transition.cross-dissolve.delete", "timeline.transition.audio-crossfade.delete", "timeline.transition.wipe-left-to-right.delete" -> {}
            case "timeline.temporal.set-rate" -> fields(fields, "integer", "numerator", "denominator");
            case "timeline.temporal.set-direction" -> fields(fields, "string", "direction");
            case "timeline.temporal.freeze" -> fields(fields, "string", "sourcePosition");
            case "audio.gain.set" -> fields(fields, "number", "linear");
            case "audio.balance.set" -> fields(fields, "number", "value");
            case "audio.mute.set" -> fields(fields, "boolean", "muted");
            case "timeline.group.create" -> {
                fields(fields, "string", "groupId");
                fields(fields, "string-array", "members");
            }
            case "timeline.group.update-members" -> {
                fields.put("membersToAdd", new Field("string-array", false));
                fields.put("membersToRemove", new Field("string-array", false));
            }
            case "timeline.sync.create" -> fields(fields, "string", "endpointA", "endpointB", "localAnchorA", "localAnchorB");
            case "timeline.sync.update-anchor" -> fields(fields, "string", "localAnchorA", "localAnchorB");
            case "timeline.alignment.create" -> {
                fields(fields, "string", "alignmentId");
                fields(fields, "string-array", "sourceUnits", "derivedUnits");
                fields.put("attributes", new Field("alignment-attribute-array", false));
            }
            case "timeline.delete", "timeline.clip.ripple-delete", "timeline.clip.effect.remove", "timeline.sync.remove", "timeline.group.remove" -> {}
            default -> {
                if (definition.targetKind() != OperationDefinition.TargetKind.TEXT) {
                    throw new IllegalArgumentException("Unknown Timeline transport contract");
                }
                for (var field : definition.parameterType().getRecordComponents()) {
                    if (!field.getName().equals("textElementId")) {
                        fields(fields, field.getType().getSimpleName(), field.getName());
                    }
                }
            }
        }
        boolean aspect = definition.equals(OperationDefinition.V3.SET_COMPOSITION_ASPECT);
        String target = definition.targetKind() == OperationDefinition.TargetKind.TEXT
                ? (definition.equals(OperationDefinition.V1.ADD_TEXT_ELEMENT) ? "TIMELINE" : "TEXT_ELEMENT")
                : definition.targetKind().name();
        return new Description(id, definition.version().toString(), definition.lifecycle().name(), target,
                definition.minCardinality(), definition.maxCardinality(), batch ? "BATCH" : "DEDICATED_ENTRY",
                batch ? List.of("PREVIEW", "APPLY") : List.of(), Map.copyOf(fields),
                aspect ? List.of("source-display-aspect-v1") : List.of(), "ONE_TIMELINE_REVISION", batch ? new ResultContract(List.of("APPLIED", "NO_OP"), "newRevisionId", "newContentHash")
                        : new ResultContract(List.of("APPLIED", "NO_OP"), "newRevisionId", "resultContentHash|unchangedContentHash"),
                id.replace('.', ' ').replace('-', ' '), Map.of("inspect", "PROJECT.READ", "apply", "PROJECT.WRITE"),
                "An omitted version selects the definition version pinned by batch protocol v2.",
                List.of("exact scoped revision and content hash", "typed selector and parameter validation",
                        "candidate Timeline invariants"));
    }

    private static void fields(Map<String, Field> result, String type, String... names) {
        for (String name : names) result.put(name, new Field(type, true));
    }

    static void validate(OperationDefinition definition, TimelineOperationStep step, Map<String, Object> values) {
        Description wire = describe(definition);
        if (definition.equals(OperationDefinition.V3.SET_VIDEO_TRANSFORM)
                && (!(values.get("format") instanceof String format) || !wire.parameters().get("format").allowedValues().contains(format))) {
            throw new IllegalArgumentException("Unsupported composition transform format");
        }
        if (!wire.parameters().keySet().containsAll(values.keySet())) {
            throw new IllegalArgumentException("Unknown semantic parameter");
        }
        wire.parameters().forEach((name, field) -> {
            if (field.required() && !values.containsKey(name)) throw new IllegalArgumentException(name + " required");
            if (!field.allowedValues().isEmpty() && values.containsKey(name)
                    && (!(values.get(name) instanceof String value) || !field.allowedValues().contains(value))) {
                throw new IllegalArgumentException(name + " must be one of " + field.allowedValues());
            }
            if ("single-clip-id-array".equals(field.type()) && (!(values.get(name) instanceof List<?> ids) || ids.size() != 1)) {
                throw new IllegalArgumentException("Ripple Insert requires exactly one clip in " + name);
            }
            if (values.containsKey(name) && values.get(name) == null && !"cue-selected-text-fade".equals(field.type())
                    && !"cue-decoration".equals(field.type())) {
                throw new IllegalArgumentException(name + " cannot be null");
            }
        });
        var t = step.target();
        var keys = new java.util.HashSet<String>();
        if (t != null) {
            if (t.clipId() != null) keys.add("clipId");
            if (t.clipIds() != null) keys.add("clipIds");
            if (t.audioTrackId() != null) keys.add("audioTrackId");
            if (t.groupId() != null) keys.add("groupId");
            if (t.syncIdentityKey() != null) keys.add("syncIdentityKey");
            if (t.transitionId() != null) keys.add("transitionId");
            if (t.textElementId() != null) keys.add("textElementId");
        }
        if (definition.equals(OperationDefinition.V1.CREATE_GROUP)) {
            if (t != null || !(values.get("members") instanceof List<?> members)
                    || members.size() < definition.minCardinality() || new java.util.HashSet<>(members).size() != members.size()) {
                throw new IllegalArgumentException("Group creation requires distinct member identities as its clip scope");
            }
        }
        boolean valid = switch (wire.target()) {
            case "TIMELINE", "ALIGNMENT" -> t == null;
            case "AUDIO" -> keys.equals(Set.of("clipId", "audioTrackId"));
            case "GROUP" -> keys.equals(Set.of("groupId"));
            case "SYNC" -> keys.equals(Set.of("syncIdentityKey"));
            case "TRANSITION" -> keys.equals(Set.of("transitionId"));
            case "TEXT_ELEMENT" -> keys.equals(Set.of("textElementId"));
            case "CLIP_SCOPE" -> keys.equals(Set.of("clipId"))
                    || keys.equals(Set.of("clipIds")) && !t.clipIds().isEmpty()
                    || t == null && definition.equals(OperationDefinition.V1.CREATE_GROUP);
            default -> false;
        };
        if (t != null && t.clipIds() != null && (t.clipIds().size() > definition.maxCardinality()
                || new java.util.HashSet<>(t.clipIds()).size() != t.clipIds().size())) {
            throw new IllegalArgumentException("Invalid clip selection cardinality");
        }
        if (!valid) throw new IllegalArgumentException("Target coordinates differ from definition");
    }
}
