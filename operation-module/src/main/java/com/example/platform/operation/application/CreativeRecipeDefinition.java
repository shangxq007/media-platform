package com.example.platform.operation.application;

import com.example.platform.operation.operation.OperationDefinition;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.semantics.effect.*;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/** Portable, ordered primitives captured from an immutable authored revision. Only destination pins enter a batch. */
public record CreativeRecipeDefinition(List<Slot> slots) {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS);
    private static final TypeReference<Map<String,Object>> PARAMETERS = new TypeReference<>() {};
    public enum Primitive {
        TRANSFORM(OperationDefinition.V3.SET_VIDEO_TRANSFORM),
        LAYER(OperationDefinition.V3.SET_PICTURE_LAYER),
        CHANNELS(OperationDefinition.V3.SET_PICTURE_CHANNELS);
        public final OperationDefinition definition;
        Primitive(OperationDefinition definition) { this.definition = definition; }
    }
    public record Capture(String slot, String clipId, List<Primitive> edits) {}
    public record Edit(Primitive primitive, String definitionId, String version, Map<String,Object> parameters) {}
    public record Slot(String name, String type, String authoredDuration, List<Edit> edits) {}
    public record Binding(String slot, String clipId, String artifactId, String contentDigest, String streamId) {}
    public record ResolvedBinding(Binding placement, String start, String duration) {}
    public record Expansion(List<ResolvedBinding> bindings, List<TimelineOperationStep> operations) {}

    public CreativeRecipeDefinition { slots = List.copyOf(slots); }

    public static String digest(Object value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(JSON.writeValueAsBytes(value)));
        } catch (com.fasterxml.jackson.core.JsonProcessingException | NoSuchAlgorithmException invalid) {
            throw new IllegalStateException("Cannot fingerprint recipe data", invalid);
        }
    }

    public static CreativeRecipeDefinition capture(TimelineDocument document, List<Capture> selections) {
        if (selections == null || selections.isEmpty() || selections.size() > 8)
            throw new IllegalArgumentException("Select one to eight picture placements");
        var names = new HashSet<String>();
        var targets = new HashSet<String>();
        var slots = new ArrayList<Slot>();
        for (var selection : selections) {
            if (selection == null || selection.slot() == null || !selection.slot().matches("[\\p{L}\\p{N}_ -]{1,48}")
                    || selection.slot().isBlank() || !names.add(selection.slot()) || !targets.add(selection.clipId()))
                throw new IllegalArgumentException("Use distinct slot names and placements");
            var clip = picture(document, selection.clipId());
            var edits = new ArrayList<Edit>();
            int previous = -1;
            if (selection.edits() == null || selection.edits().isEmpty()) throw new IllegalArgumentException("Select authored settings for " + selection.slot());
            for (var primitive : selection.edits()) {
                if (primitive == null || primitive.ordinal() <= previous)
                    throw new IllegalArgumentException("Order each slot by transform, layer, then channels");
                previous = primitive.ordinal();
                Map<String,Object> parameters = switch (primitive) {
                    case TRANSFORM -> {
                        if (clip.getTransform().pivot() == null) throw new IllegalArgumentException("Author a spatial pivot on " + selection.slot());
                        yield JSON.convertValue(clip.getTransform(), PARAMETERS);
                    }
                    case LAYER -> PictureLayer.forEffects(clip.getEffects()).parameters();
                    case CHANNELS -> {
                        var channels = authoredChannels(document, clip);
                        if (channels.isEmpty()) throw new IllegalArgumentException("Author picture keys on " + selection.slot());
                        yield Map.of("channels", channels.stream().map(CreativeRecipeDefinition::channelParameters).toList());
                    }
                };
                edits.add(new Edit(primitive, primitive.definition.definitionId().value(), primitive.definition.version().toString(), parameters));
            }
            slots.add(new Slot(selection.slot(), "picture-placement", exact(duration(clip)), List.copyOf(edits)));
        }
        return new CreativeRecipeDefinition(slots);
    }

    private static List<PictureChannel> authoredChannels(TimelineDocument document, TimelineClip clip) {
        return document.getAutomations().stream().filter(curve -> PictureAnimation.belongs(curve, clip.getClipId().value(),
                PictureAnimation.opacityTarget(clip))).map(curve -> PictureChannel.read(curve, clip.getStartTime()))
                .sorted(Comparator.comparing(PictureChannel::property)).toList();
    }

    private static Map<String,Object> channelParameters(PictureChannel channel) {
        var keys = new ArrayList<Map<String,Object>>();
        for (var key : channel.keys()) {
            var fields = new TreeMap<String,Object>();
            fields.put("time", exact(key.time()));
            fields.put("value", key.value());
            fields.put("easing", key.easing().mode().name());
            if (key.easing().controls() != null) fields.put("controls", JSON.convertValue(key.easing().controls(), PARAMETERS));
            keys.add(fields);
        }
        return Map.of("property", channel.property().name(), "keys", keys);
    }

    public Expansion expand(TimelineDocument document, List<Binding> bindings) {
        if (bindings == null || bindings.size() != slots.size()) throw new IllegalArgumentException("Bind every slot once in authored order");
        var operations = new ArrayList<TimelineOperationStep>();
        var resolved = new ArrayList<ResolvedBinding>();
        var targets = new HashSet<String>();
        for (int i = 0; i < slots.size(); i++) {
            var slot = slots.get(i);
            var binding = bindings.get(i);
            if (binding == null || !slot.name().equals(binding.slot()) || !targets.add(binding.clipId()))
                throw new IllegalArgumentException("Bind a distinct explicit picture placement for " + slot.name());
            var clip = picture(document, binding.clipId());
            if (!Objects.equals(clip.getArtifactId(), binding.artifactId()) || !Objects.equals(clip.getContentDigest(), binding.contentDigest())
                    || !Objects.equals(clip.getMediaStreamId(), binding.streamId()))
                throw new IllegalArgumentException("Refresh destination media pins for " + slot.name());
            resolved.add(new ResolvedBinding(binding, exact(clip.getStartTime()), exact(duration(clip))));
            for (var edit : slot.edits()) {
                if (!edit.primitive().definition.definitionId().value().equals(edit.definitionId())
                        || !edit.primitive().definition.version().toString().equals(edit.version()))
                    throw new IllegalArgumentException("Operation version unavailable for " + slot.name() + ": " + edit.definitionId());
                if (edit.primitive() == Primitive.CHANNELS) {
                    var channels = JSON.valueToTree(edit.parameters()).path("channels");
                    var existing = authoredChannels(document, clip);
                    for (var channel : channels) {
                        var times = new HashSet<MediaTime>();
                        for (var key : channel.path("keys")) times.add(MediaTime.parse(key.path("time").asText()));
                        if (existing.stream().filter(c -> c.property().name().equals(channel.path("property").asText()))
                                .flatMap(c -> c.keys().stream()).anyMatch(key -> !times.contains(key.time()))) {
                            throw new IllegalArgumentException("Existing keys would be removed on " + binding.clipId() + " / " + channel.path("property").asText());
                        }
                    }
                }
                operations.add(new TimelineOperationStep(edit.definitionId(), edit.version(),
                        new TimelineBatchCommand.Target(clip.getClipId().value(), null, null, null, null), edit.parameters(), null));
            }
        }
        return new Expansion(List.copyOf(resolved), List.copyOf(operations));
    }

    private static TimelineClip picture(TimelineDocument document, String id) {
        return document.getTracks().stream().filter(t -> t.type() == TrackType.VIDEO).flatMap(t -> t.clips().stream())
                .filter(c -> c.getClipId().value().equals(id) && "MEDIA_STREAM".equals(c.getSourceKind()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("Select a local picture placement: " + id));
    }
    private static MediaTime duration(TimelineClip clip) { return clip.getEndTime().subtract(clip.getStartTime()); }
    private static String exact(MediaTime t) { return t.ticks() + "/" + t.timeScale(); }
}
