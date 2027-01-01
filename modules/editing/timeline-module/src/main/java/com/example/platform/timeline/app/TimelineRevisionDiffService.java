package com.example.platform.timeline.app;

import com.example.platform.timeline.api.revision.TimelineRevisionDiff;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.semantics.relationship.RelationshipCanonicalSemantics;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.stereotype.Service;

/** Summary and detail use the same pair of canonical documents and the same changes. */
@Service
public class TimelineRevisionDiffService implements TimelineRevisionDiff {
    private static final ObjectMapper MAPPER = TimelineDocumentJsonSerializer.mapper();

    @Override
    public ChangeSummary summarize(String parentJson, String currentJson) {
        if (parentJson != null && !parentJson.isBlank()) {
            return compare(parentJson, currentJson).summary();
        }
        try {
            var initial = index(TimelineDocumentJsonSerializer.deserialize(currentJson));
            return new ChangeSummary(true, initial.tracks().size(), 0, 0, initial.clips().size(), 0, 0,
                    initial.assets().size(), 0, 0, 0);
        } catch (IllegalArgumentException invalid) {
            return ChangeSummary.unsupported();
        }
    }

    @Override
    public String summarizeJson(String parentJson, String currentJson) {
        try {
            return MAPPER.writeValueAsString(summarize(parentJson, currentJson));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return "{}";
        }
    }

    @Override
    public DetailedCompare compare(String fromJson, String toJson) {
        try {
            return compareDocuments(TimelineDocumentJsonSerializer.deserialize(fromJson),
                    TimelineDocumentJsonSerializer.deserialize(toJson));
        } catch (IllegalArgumentException invalid) {
            return new DetailedCompare(false, ChangeSummary.unsupported(), List.of());
        }
    }

    DetailedCompare compareDocuments(TimelineDocument from, TimelineDocument to) {
        var a = index(from);
        var b = index(to);
        List<EntityChange> changes = new ArrayList<>();
        var tracks = diff("track", a.tracks(), b.tracks(), changes);
        var clips = diff("clip", a.clips(), b.clips(), changes);
        var assets = diff("asset", a.assets(), b.assets(), changes);
        diff("transition", a.transitions(), b.transitions(), changes);
        diff("automation", a.automations(), b.automations(), changes);
        diff("textElement", a.text(), b.text(), changes);
        diff("relationship", a.relationships(), b.relationships(), changes);
        diff("audioMix", Map.of("audioMix", from.getAudioMix()), Map.of("audioMix", to.getAudioMix()), changes);
        diff("metadata", Map.of("metadata", from.getMetadata()), Map.of("metadata", to.getMetadata()), changes);
        return new DetailedCompare(true, new ChangeSummary(true,
                tracks.added(), tracks.removed(), tracks.modified(),
                clips.added(), clips.removed(), clips.modified(),
                assets.added(), assets.removed(), 0, 0), List.copyOf(changes));
    }

    private record Counts(int added, int removed, int modified) {}

    private static Counts diff(String kind, Map<String, ?> before, Map<String, ?> after, List<EntityChange> out) {
        var ids = new TreeSet<>(before.keySet());
        ids.addAll(after.keySet());
        int added = 0, removed = 0, modified = 0;
        for (String id : ids) {
            if (!after.containsKey(id)) {
                out.add(new EntityChange(kind, id, "removed"));
                removed++;
            } else if (!before.containsKey(id)) {
                out.add(new EntityChange(kind, id, "added"));
                added++;
            } else if (!before.get(id).equals(after.get(id))) {
                out.add(new EntityChange(kind, id, "modified"));
                modified++;
            }
        }
        return new Counts(added, removed, modified);
    }

    private record PositionedTrack(int position, JsonNode content) {}
    private record Index(Map<String, PositionedTrack> tracks, Map<String, JsonNode> clips,
                         Map<String, String> assets, Map<String, JsonNode> transitions,
                         Map<String, JsonNode> automations, Map<String, JsonNode> text,
                         Map<String, JsonNode> relationships) {}

    private static Index index(TimelineDocument document) {
        var tracks = new LinkedHashMap<String, PositionedTrack>();
        var clips = new LinkedHashMap<String, JsonNode>();
        var assets = new LinkedHashMap<String, String>();
        for (var track : document.getTracks()) {
            // Use the governed wire representation. TimelineClip has no value equality.
            JsonNode content = MAPPER.valueToTree(track);
            unique(tracks, track.trackId(), new PositionedTrack(tracks.size(), content));
            int position = 0;
            for (var clip : track.clips()) {
                unique(clips, clip.getClipId().value(), content.path("clips").required(position++));
                String id = clip.getArtifactId();
                if (id != null && !id.isBlank()) assets.put(id, id);
            }
        }
        var transitions = new LinkedHashMap<String, JsonNode>();
        var automations = new LinkedHashMap<String, JsonNode>();
        var text = new LinkedHashMap<String, JsonNode>();
        var relationships = new LinkedHashMap<String, JsonNode>();
        for (var transition : document.getTransitions()) {
            unique(transitions, transition.transitionId(), MAPPER.valueToTree(transition));
        }
        for (var curve : document.getAutomations()) {
            unique(automations, curve.automationId(), MAPPER.valueToTree(curve));
        }
        for (var element : document.getTextElements()) {
            unique(text, element.id().value(), MAPPER.valueToTree(element));
        }
        for (var relationship : document.getSemanticRelationships()) {
            unique(relationships, RelationshipCanonicalSemantics.canonicalKey(relationship),
                    MAPPER.valueToTree(relationship));
        }
        return new Index(tracks, clips, assets, transitions, automations, text, relationships);
    }

    private static <T> void unique(Map<String, T> index, String id, T value) {
        if (id == null || id.isBlank() || index.putIfAbsent(id, value) != null) {
            throw new IllegalArgumentException("Missing or duplicate Timeline entity identity");
        }
    }
}
