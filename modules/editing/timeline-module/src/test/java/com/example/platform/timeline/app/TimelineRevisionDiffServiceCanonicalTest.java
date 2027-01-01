package com.example.platform.timeline.app;

import com.example.platform.timeline.api.revision.TimelineRevisionDiff;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.api.revision.TimelineSnapshotView;
import com.example.platform.timeline.canonical.TimelineClipId;
import com.example.platform.timeline.canonical.TimelineContentDigester;
import com.example.platform.timeline.semantics.relationship.AlignmentId;
import com.example.platform.timeline.semantics.relationship.AlignmentRelationship;
import com.example.platform.timeline.semantics.relationship.SemanticRelationship;
import com.example.platform.timeline.semantics.relationship.SourceBaseline;
import com.example.platform.timeline.semantics.relationship.SourceUnitId;
import com.example.platform.timeline.semantics.relationship.SyncRelationship;
import java.util.Optional;
import java.util.Set;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import java.util.List;
import org.junit.jupiter.api.Test;

class TimelineRevisionDiffServiceCanonicalTest {

    private final TimelineRevisionDiffService service = new TimelineRevisionDiffService();

    @Test
    void compareDescribesTheRequestedDirectionForCanonicalDocuments() {
        String from = payload("clip-from", "asset-from");
        String to = payload("clip-to", "asset-to");

        var forward = service.compare(from, to);
        var reverse = service.compare(to, from);

        assertTrue(forward.supported());
        assertEquals(List.of(
                new TimelineRevisionDiff.EntityChange("clip", "clip-from", "removed"),
                new TimelineRevisionDiff.EntityChange("clip", "clip-to", "added"),
                new TimelineRevisionDiff.EntityChange("asset", "asset-from", "removed"),
                new TimelineRevisionDiff.EntityChange("asset", "asset-to", "added")),
                forward.entities().stream()
                        .filter(e -> !"track".equals(e.kind()))
                        .toList());
        assertEquals("added", reverse.entities().stream()
                .filter(e -> e.entityId().equals("clip-from")).findFirst().orElseThrow().action());
        assertEquals("removed", reverse.entities().stream()
                .filter(e -> e.entityId().equals("clip-to")).findFirst().orElseThrow().action());
    }

    @Test
    void changesToEarlierSyncAndAlignmentSurviveLaterPairsInBothDirections() {
        var early = sync("a", "b", 20);
        var last = sync("c", "d", 10);
        var alignment = alignment("first", "derived-1");
        var second = alignment("last", "derived-2");
        var before = withRelationships(early, last, alignment, second);
        var after = withRelationships(sync("a", "b", 30), last, alignment("first", "changed"), second);
        var removed = withRelationships(last, second);
        var expected = List.of(new TimelineRevisionDiff.EntityChange("relationship", "alignment:first", "modified"),
                new TimelineRevisionDiff.EntityChange("relationship", "sync:a:b", "modified"));
        assertEquals(expected, service.compare(before, after).entities());
        assertEquals(expected, service.compare(after, before).entities());
        for (String action : List.of("added", "removed")) {
            var result = action.equals("removed") ? service.compare(before, removed) : service.compare(removed, before);
            assertEquals(List.of(new TimelineRevisionDiff.EntityChange("relationship", "alignment:first", action),
                    new TimelineRevisionDiff.EntityChange("relationship", "sync:a:b", action)), result.entities());
        }
        assertFalse(service.compare(before, withRelationships(early, early)).supported());
        assertFalse(service.compare(before, withRelationships(alignment, alignment)).supported());
        assertFalse(service.compare(before, "broken").supported());
        assertTrue(service.compare(before, withRelationships(second, last, alignment, early)).entities().isEmpty());
    }

    private static SyncRelationship sync(String a, String b, long anchor) {
        return SyncRelationship.of(TimelineClipId.of(b), MediaTime.ZERO,
                TimelineClipId.of(a), MediaTime.ofMillis(anchor));
    }

    private static AlignmentRelationship alignment(String id, String derived) {
        return new AlignmentRelationship(AlignmentId.of(id), Set.of(SourceUnitId.of("source")),
                Set.of(SourceUnitId.of(derived)), new SourceBaseline("r1", "a".repeat(64)), List.of());
    }

    private static String withRelationships(SemanticRelationship... relationships) {
        var tracks = List.of("a", "b", "c", "d").stream()
                .map(id -> TimelineDocumentJsonSerializer.deserialize(payload(id, "asset-" + id)).getTracks().getFirst())
                .map(track -> new TimelineTrack(track.clips().getFirst().getClipId().value() + "-track",
                        track.name(), track.type(), track.clips())).toList();
        return TimelineDocumentJsonSerializer.serialize(new TimelineDocument(
                TimelineDocument.CURRENT_SCHEMA_VERSION, tracks, TimelineMetadata.empty(), null, List.of(relationships)));
    }

    @Test
    void trackNameAndOrderAffectSummaryAndDetailsTogether() {
        var a = new TimelineTrack("a", "A", TrackType.VIDEO, List.of());
        var b = new TimelineTrack("b", "B", TrackType.VIDEO, List.of());
        var renamed = new TimelineTrack("a", "new", TrackType.VIDEO, List.of());
        String original = tracks(a, b);
        assertEquals(2, service.summarize(null, original).tracksAdded());
        assertEquals(0, service.compare(original, original).entities().size());
        var moved = service.compare(original, tracks(b, a));
        assertEquals(2, moved.summary().tracksModified());
        assertEquals(List.of("a", "b"), moved.entities().stream()
                .map(TimelineRevisionDiff.EntityChange::entityId).toList());
        assertEquals(1, service.summarize(original, tracks(renamed, b)).tracksModified());
        assertFalse(service.compare(original, tracks(a, a)).supported());
    }

    private static String tracks(TimelineTrack... tracks) {
        return TimelineDocumentJsonSerializer.serialize(new TimelineDocument(
                TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(tracks), TimelineMetadata.empty()));
    }

    @Test
    void ownedCompareRejectsMismatchedContentAndVersionInsteadOfReportingNoChange() {
        var repo = mock(TimelineRevisionRepository.class);
        var snapshots = mock(TimelineSnapshotService.class);
        var query = new TimelineRevisionDiffQuery(repo, snapshots, service);
        var json = payload("clip", "asset");
        String hash = new TimelineContentDigester().digest(TimelineDocumentJsonSerializer.deserialize(json));
        String version = TimelineDocument.CURRENT_SCHEMA_VERSION;
        for (var id : List.of("from", "to")) {
            var row = new TimelineRevisionRepository.RevisionRow(id, "p", "t", null, 1, id, 1,
                    hash, version, "edit", "u", null, null, "{}", null, null, false, null, null, null);
            when(repo.findOwnedById(id, "p", "t")).thenReturn(Optional.of(row));
            when(snapshots.findOwnedById("p", "t", id)).thenReturn(
                    Optional.of(new TimelineSnapshotView(id, "p", "t", json, version)));
        }
        assertTrue(query.compareRevisions("p", "t", "from", "to").entityChanges().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> query.compareRevisions("other", "t", "from", "to"));
        assertThrows(IllegalArgumentException.class, () -> query.compareRevisions("p", "other", "from", "to"));
        for (var invalid : List.of(
                new TimelineSnapshotView("to", "p", "t", json, "timeline-1.0"),
                new TimelineSnapshotView("to", "p", "t", payload("changed", "asset"), version),
                new TimelineSnapshotView("to", "p", "t", "{}", version))) {
            when(snapshots.findOwnedById("p", "t", "to")).thenReturn(Optional.of(invalid));
            assertThrows(IllegalArgumentException.class, () -> query.compareRevisions("p", "t", "from", "to"));
            assertThrows(IllegalArgumentException.class, () -> query.compareRevisions("p", "t", "to", "from"));
        }
    }

    private static String payload(String clipId, String assetId) {
        TimelineClip clip = new TimelineClip(
                clipId, "stream-1", assetId, "a".repeat(64),
                MediaTime.ZERO, MediaTime.ofMillis(1_000),
                MediaTime.ZERO, MediaTime.ofMillis(1_000), "MEDIA_STREAM");
        TimelineDocument document = new TimelineDocument(
                TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("track-1", "Video", TrackType.VIDEO, List.of(clip))),
                TimelineMetadata.empty());
        return TimelineDocumentJsonSerializer.serialize(document);
    }
}
