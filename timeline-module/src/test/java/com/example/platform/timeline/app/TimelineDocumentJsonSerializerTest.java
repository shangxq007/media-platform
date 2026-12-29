package com.example.platform.timeline.app;

import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.api.revision.TimelineSnapshotView;
import java.util.Optional;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.example.platform.shared.time.MediaTime;

import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Contract P serializer unit tests (PTCSG_REAL_RENDER_SUBTITLE_VERTICAL_SLICE_V1).
 * Proves: digest-equivalent base serialization, governed captions.v1 -> textOverlays
 * expansion, escaping, and malformed-caption tolerance.
 */
class TimelineDocumentJsonSerializerTest {

    @Test
    void preserveRecordedPredecessorAndRejectRetargeting() throws Exception {
        var doc = sampleDocument(Map.of());
        String encoded = TimelineDocumentJsonSerializer.serialize(doc);
        assertFalse(encoded.contains("mediaAssetId"));
        String old = encoded.replace("timeline-2.0", "timeline-1.0")
                .replace("\"mediaStreamId\":", "\"mediaAssetId\":\"artifact-1\",\"mediaStreamId\":");
        assertNotEquals(encoded, old);
        String commitment = java.util.Base64.getEncoder().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256")
                        .digest(old.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var digester = new TimelineContentDigester();
        assertEquals(commitment, digester.predecessorDigest(old));
        var projected = TimelineDocumentJsonSerializer.deserialize(old);
        assertEquals(encoded, TimelineDocumentJsonSerializer.serialize(projected));
        assertNotEquals(commitment, digester.digest(projected));
        for (String invalid : List.of(
                old.replace("\"mediaAssetId\":\"artifact-1\"", "\"mediaAssetId\":\"other\""),
                old.replace("\"artifactId\":\"artifact-1\",", ""),
                old.replace("stream-main", ""),
                old.replace("a".repeat(64), "invalid"),
                old.replace("timeline-1.0", "timeline-2.0"))) {
            assertNotEquals(old, invalid);
            assertThrows(IllegalArgumentException.class, () -> TimelineDocumentJsonSerializer.deserialize(invalid));
        }
    }

    @Test
    void predecessorReopensUnderItsOwnDigestAndWrongMetadataOrContentIsRejected() {
        String old = TimelineDocumentJsonSerializer.serialize(sampleDocument(Map.of()))
                .replace("timeline-2.0", "timeline-1.0")
                .replace("\"mediaStreamId\":", "\"mediaAssetId\":\"artifact-1\",\"mediaStreamId\":");
        String hash = new TimelineContentDigester().predecessorDigest(old);
        var revisions = mock(TimelineRevisionRepository.class);
        var snapshots = mock(TimelineSnapshotService.class);
        var service = new TimelineRevisionQueryService(revisions, snapshots);
        var owned = new TimelineRevisionRepository.RevisionRow("r", "p", "t", null, 1, "s", 1,
                hash, "timeline-1.0", "edit", "u", null, null, null, null, null, false, null, null, null);
        when(revisions.findOwnedById("r", "p", "t")).thenReturn(Optional.of(owned));
        String expanded = old.substring(0, old.length() - 1) + ",\"textOverlays\":[]}";
        when(snapshots.findOwnedById("p", "t", "s")).thenReturn(
                Optional.of(new TimelineSnapshotView("s", "p", "t", expanded, "timeline-1.0")));
        var result = service.getRevisionSnapshotPayload("p", "t", "r").orElseThrow();
        assertEquals(old, result.canonicalTimelineJson());
        assertEquals("timeline-1.0", result.schemaVersion());
        for (var invalid : List.of(
                new TimelineSnapshotView("s", "p", "t", old.replace("Test", "edited"), "timeline-1.0"),
                new TimelineSnapshotView("s", "p", "t", old, null),
                new TimelineSnapshotView("s", "p", "t", old, "timeline-2.0"),
                new TimelineSnapshotView("s", "p", "t", old.replace("timeline-1.0", "timeline-2.0"), "timeline-1.0"),
                new TimelineSnapshotView("s", "p", "t", "{}", "timeline-1.0"),
                new TimelineSnapshotView("s", "other", "t", old, "timeline-1.0"),
                new TimelineSnapshotView("s", "p", "other", old, "timeline-1.0"),
                new TimelineSnapshotView("other", "p", "t", old, "timeline-1.0"))) {
            when(snapshots.findOwnedById("p", "t", "s")).thenReturn(Optional.of(invalid));
            assertTrue(service.getRevisionSnapshotPayload("p", "t", "r").isEmpty());
        }
    }

    private TimelineDocument sampleDocument(Map<String, String> properties) {
        var clip = new TimelineClip("clip-1", "stream-main", "artifact-1", "a".repeat(64),
                MediaTime.ofRational(0, 1), MediaTime.ofRational(10, 1), MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
        var track = new TimelineTrack("track-1", "Main", TrackType.VIDEO, List.of(clip));
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(track), new TimelineMetadata("Test", "", properties));
    }

    @Test
    void baseSerialization_isDigestEquivalentToOriginalDocument() throws Exception {
        TimelineDocument doc = sampleDocument(Map.of());
        String json = TimelineDocumentJsonSerializer.serialize(doc);
        TimelineContentDigester digester = new TimelineContentDigester();
        // The base serialization must produce the same digest as the document itself.
        assertEquals(java.util.Base64.getEncoder().encodeToString(
                        java.security.MessageDigest.getInstance("SHA-256")
                                .digest(json.getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                digester.digest(doc));
        JsonNode root = assertDoesNotThrow(() -> TimelineDocumentJsonSerializer.mapper().readTree(json));
        assertEquals(TimelineDocument.CURRENT_SCHEMA_VERSION, root.path("schemaVersion").asText());
        assertTrue(root.path("tracks").isArray());
        assertTrue(root.path("metadata").isObject());
        // No caption expansion when the governed key is absent.
        assertFalse(root.has("textOverlays"));
    }

    @Test
    void noCaptions_serializeWithCaptions_emitsNoTextOverlays() {
        TimelineDocument doc = sampleDocument(Map.of());
        JsonNode root = assertDoesNotThrow(
                () -> TimelineDocumentJsonSerializer.mapper().readTree(
                        TimelineDocumentJsonSerializer.serializeWithCaptions(doc)));
        assertFalse(root.has("textOverlays"));
    }

    @Test
    void captionsV1_expandsIntoTextOverlaysArray() {
        String captions = """
                [
                  {"id":"cue-1","text":"Hello <world> & \\\"friends\\\"","startMs":1000,"durationMs":1000},
                  {"id":"cue-2","text":"你好，字幕","startMs":2000,"durationMs":1000}
                ]""";
        TimelineDocument doc = sampleDocument(Map.of(TimelineDocumentJsonSerializer.CAPTIONS_V1_METADATA_KEY, captions));
        JsonNode root = assertDoesNotThrow(
                () -> TimelineDocumentJsonSerializer.mapper().readTree(
                        TimelineDocumentJsonSerializer.serializeWithCaptions(doc)));
        assertTrue(root.has("textOverlays"), "textOverlays must be expanded from governed captions.v1");
        JsonNode overlays = root.path("textOverlays");
        assertEquals(2, overlays.size());
        assertEquals("cue-1", overlays.get(0).path("id").asText());
        assertEquals("Hello <world> & \"friends\"", overlays.get(0).path("text").asText());
        assertEquals(1000L, overlays.get(0).path("startMs").asLong());
        assertEquals(1000L, overlays.get(0).path("durationMs").asLong());
        assertEquals("你好，字幕", overlays.get(1).path("text").asText());
    }

    @Test
    void malformedCaptions_tolerated_noTextOverlays() {
        TimelineDocument doc = sampleDocument(
                Map.of(TimelineDocumentJsonSerializer.CAPTIONS_V1_METADATA_KEY, "{not-json"));
        JsonNode root = assertDoesNotThrow(
                () -> TimelineDocumentJsonSerializer.mapper().readTree(
                        TimelineDocumentJsonSerializer.serializeWithCaptions(doc)));
        assertFalse(root.has("textOverlays"));
        // The document itself still persists unchanged.
        assertEquals(TimelineDocument.CURRENT_SCHEMA_VERSION, root.path("schemaVersion").asText());
    }

    @Test
    void serializer_isDeterministic() {
        String captions = """
                [{"id":"cue-1","text":"deterministic","startMs":1000,"durationMs":500}]""";
        TimelineDocument doc = sampleDocument(Map.of(TimelineDocumentJsonSerializer.CAPTIONS_V1_METADATA_KEY, captions));
        String a = TimelineDocumentJsonSerializer.serializeWithCaptions(doc);
        String b = TimelineDocumentJsonSerializer.serializeWithCaptions(doc);
        assertEquals(a, b);
    }
}