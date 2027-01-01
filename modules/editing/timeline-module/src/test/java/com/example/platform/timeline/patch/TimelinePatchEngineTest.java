package com.example.platform.timeline.patch;

import com.example.platform.shared.time.MediaTime;

import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.DisplayName;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TimelinePatchEngineTest {

    private static final String PRODUCT_ID = "prod-test";
    private static final String PATCH_ID = "patch-001";
    private static final String BASE_REV = "rev-base";
    private static final String BASE_DIGEST = "digest-base";

    @Test
    @DisplayName("Add track to empty document")
    void addTrack_emptyDocument() {
        TimelineDocument base = emptyDocument();
        TimelineTrack track = new TimelineTrack("track-1", "Video 1", TrackType.VIDEO, List.of());
        TimelinePatch patch = patch(new TimelinePatchOperation.AddTrack("op1", track, 0));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isSuccess());
        TimelineDocument resultDoc = ((PatchApplicationResult.Success) result).document();
        assertEquals(1, resultDoc.getTracks().size());
        assertEquals("track-1", resultDoc.getTracks().get(0).trackId());
    }

    @Test
    @DisplayName("Remove track")
    void removeTrack() {
        TimelineDocument base = documentWithTrack("track-1");
        TimelinePatch patch = patch(new TimelinePatchOperation.RemoveTrack("op1", "track-1"));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isSuccess());
        assertEquals(0, ((PatchApplicationResult.Success) result).document().getTracks().size());
    }

    @Test
    @DisplayName("Update track property")
    void updateTrackProperty() {
        TimelineDocument base = documentWithTrack("track-1");
        TimelinePatch patch = patch(new TimelinePatchOperation.UpdateTrackProperty("op1", "track-1", "name", "Video 1", "Video 1 Updated"));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isSuccess());
        assertEquals("Video 1 Updated", ((PatchApplicationResult.Success) result).document().getTracks().get(0).name());
    }

    @Test
    @DisplayName("Reorder track")
    void reorderTrack() {
        TimelineDocument base = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(
                        new TimelineTrack("track-1", "V1", TrackType.VIDEO, List.of()),
                        new TimelineTrack("track-2", "V2", TrackType.VIDEO, List.of()),
                        new TimelineTrack("track-3", "V3", TrackType.VIDEO, List.of())),
                TimelineMetadata.empty());
        TimelinePatch patch = patch(new TimelinePatchOperation.ReorderTrack("op1", "track-3", 0));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isSuccess());
        List<TimelineTrack> tracks = ((PatchApplicationResult.Success) result).document().getTracks();
        assertEquals("track-3", tracks.get(0).trackId());
        assertEquals("track-1", tracks.get(1).trackId());
        assertEquals("track-2", tracks.get(2).trackId());
    }

    @Test
    @DisplayName("Add clip to track")
    void addClip() {
        TimelineDocument base = documentWithTrack("track-1");
        TimelineClip clip = new TimelineClip("clip-1", null, null, null, MediaTime.ofMicros((0) * 1000L), MediaTime.ofMicros((1000) * 1000L), MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
        TimelinePatch patch = patch(new TimelinePatchOperation.AddClip("op1", "track-1", clip, 0));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isSuccess());
        List<TimelineTrack> tracks = ((PatchApplicationResult.Success) result).document().getTracks();
        assertEquals(1, tracks.get(0).clips().size());
        assertEquals("clip-1", tracks.get(0).clips().get(0).getClipId().value());
    }

    @Test
    @DisplayName("Remove clip from track")
    void removeClip() {
        TimelineClip clip = new TimelineClip("clip-1", null, null, null,
                MediaTime.ofMicros((0) * 1000L), MediaTime.ofMicros((1000) * 1000L), MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
        TimelineDocument base = documentWithTrackAndClip("track-1", clip);
        TimelinePatch patch = patch(new TimelinePatchOperation.RemoveClip("op1", "clip-1", "track-1"));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isSuccess());
        assertEquals(0, ((PatchApplicationResult.Success) result).document().getTracks().get(0).clips().size());
    }

    @Test
    @DisplayName("Reject secondary source identity patch")
    void rejectRetiredSourcePatch() {
        TimelineClip clip = new TimelineClip("clip-1", null, null, null,
                MediaTime.ofMicros((0) * 1000L), MediaTime.ofMicros((1000) * 1000L), MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
        TimelineDocument base = documentWithTrackAndClip("track-1", clip);
        TimelinePatch patch = patch(new TimelinePatchOperation.UpdateClipProperty("op1", "clip-1", "mediaAssetId", "asset-1", "asset-2"));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertFalse(result.isSuccess());
        assertNull(clip.getArtifactId());
    }

    @Test
    @DisplayName("Move clip across tracks")
    void moveClip() {
        TimelineClip clip = new TimelineClip("clip-1", null, null, null,
                MediaTime.ofMicros((0) * 1000L), MediaTime.ofMicros((1000) * 1000L), MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
        TimelineDocument base = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(
                        new TimelineTrack("track-1", "V1", TrackType.VIDEO, List.of(clip)),
                        new TimelineTrack("track-2", "V2", TrackType.AUDIO, List.of())),
                TimelineMetadata.empty());
        TimelinePatch patch = patch(new TimelinePatchOperation.MoveClip("op1", "clip-1", "track-1", "track-2", 0));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isSuccess());
        List<TimelineTrack> tracks = ((PatchApplicationResult.Success) result).document().getTracks();
        assertEquals(0, tracks.get(0).clips().size());
        assertEquals(1, tracks.get(1).clips().size());
        assertEquals("clip-1", tracks.get(1).clips().get(0).getClipId().value());
    }

    @Test
    @DisplayName("Reorder clip in same track")
    void reorderClip() {
        TimelineClip clip1 = new TimelineClip("clip-1", null, null, null,
                MediaTime.ofMicros((0) * 1000L), MediaTime.ofMicros((1000) * 1000L), MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
        TimelineClip clip2 = new TimelineClip("clip-2", null, null, null,
                MediaTime.ofMicros((1000) * 1000L), MediaTime.ofMicros((2000) * 1000L), MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
        TimelineClip clip3 = new TimelineClip("clip-3", null, null, null,
                MediaTime.ofMicros((2000) * 1000L), MediaTime.ofMicros((3000) * 1000L), MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
        TimelineDocument base = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("track-1", "V1", TrackType.VIDEO, List.of(clip1, clip2, clip3))),
                TimelineMetadata.empty());
        TimelinePatch patch = patch(new TimelinePatchOperation.ReorderClip("op1", "clip-3", "track-1", 0));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isSuccess());
        List<TimelineClip> clips = ((PatchApplicationResult.Success) result).document().getTracks().get(0).clips();
        assertEquals("clip-3", clips.get(0).getClipId().value());
        assertEquals("clip-1", clips.get(1).getClipId().value());
        assertEquals("clip-2", clips.get(2).getClipId().value());
    }

    @Test
    void sameTrackMoveUsesThePostRemovalIndexAndCanBeMovedAgain() {
        var a = clip("a");
        var b = clip("b");
        var base = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(
                new TimelineTrack("v", "V", TrackType.VIDEO, List.of(a, b)),
                new TimelineTrack("w", "W", TrackType.VIDEO, List.of())), TimelineMetadata.empty());
        var same = new TimelinePatchOperation.MoveClip("same", "a", "v", "v", 1);
        var result = (PatchApplicationResult.Success) TimelinePatchEngine.apply(base, patch(same));
        assertEquals(List.of(b, a), result.document().getTracks().getFirst().clips());
        var across = new TimelinePatchOperation.MoveClip("across", "a", "v", "w", 0);
        var tracks = ((PatchApplicationResult.Success) TimelinePatchEngine.apply(base, patch(same, across)))
                .document().getTracks();
        assertEquals(List.of(b), tracks.getFirst().clips());
        assertEquals(List.of(a), tracks.getLast().clips());
        assertEquals(List.of(a, b), base.getTracks().getFirst().clips());
        assertTrue(base.getTracks().getLast().clips().isEmpty());
        assertTrue(TimelinePatchEngine.apply(base,
                patch(new TimelinePatchOperation.MoveClip("wrong", "a", "w", "w", 0))).isFailure());
    }

    @Test
    void rejectPositionsAgainstCurrentTracksAndClips() {
        var base = documentWithTrackAndClip("v", clip("a"));
        var track = new TimelineTrack("w", "W", TrackType.VIDEO, List.of());
        for (int pos : List.of(-1, 2)) {
            for (var op : List.<TimelinePatchOperation>of(
                    new TimelinePatchOperation.AddTrack("t", track, pos),
                    new TimelinePatchOperation.ReorderTrack("r", "v", pos),
                    new TimelinePatchOperation.AddClip("a", "v", clip("b"), pos),
                    new TimelinePatchOperation.MoveClip("m", "a", "v", "v", pos),
                    new TimelinePatchOperation.ReorderClip("c", "a", "v", pos))) {
                var failure = (PatchApplicationResult.Failure) TimelinePatchEngine.apply(base, patch(op));
                assertEquals(PatchErrorCode.TIMELINE_PATCH_POSITION_INVALID, failure.errors().getFirst().code());
                assertEquals(op.operationId(), failure.errors().getFirst().operationId());
            }
        }
        var stale = patch(new TimelinePatchOperation.RemoveClip("d", "a", "v"),
                new TimelinePatchOperation.AddClip("a", "v", clip("b"), 1));
        assertTrue(TimelinePatchEngine.apply(base, stale).isFailure());
        assertEquals(1, base.getTracks().getFirst().clips().size());
    }

    @Test
    void rejectDuplicateClipIdsInsideAnAddedTrackOrElsewhere() {
        var base = documentWithTrackAndClip("v", clip("a"));
        for (var clips : List.of(List.of(clip("a")), List.of(clip("b"), clip("b")))) {
            var track = new TimelineTrack("w", "W", TrackType.VIDEO, clips);
            var result = TimelinePatchEngine.apply(base, patch(new TimelinePatchOperation.AddTrack("op", track, 1)));
            assertEquals(PatchErrorCode.TIMELINE_PATCH_TARGET_ALREADY_EXISTS,
                    ((PatchApplicationResult.Failure) result).errors().getFirst().code());
        }
        var track = new TimelineTrack("w", "W", TrackType.VIDEO, List.of(clip("b")));
        assertTrue(TimelinePatchEngine.apply(base, patch(new TimelinePatchOperation.AddTrack("op", track, 1),
                new TimelinePatchOperation.AddClip("add", "v", clip("b"), 1))).isFailure());
    }

    private TimelineClip clip(String id) {
        return new TimelineClip(id, null, null, null, MediaTime.ZERO, MediaTime.ofMillis(1000),
                MediaTime.ZERO, MediaTime.ZERO, "MEDIA_STREAM");
    }

    @Test
    @DisplayName("Duplicate operation IDs rejected")
    void duplicateOperationIds() {
        TimelineDocument base = emptyDocument();
        TimelineTrack track = new TimelineTrack("track-1", "V1", TrackType.VIDEO, List.of());
        TimelinePatch patch = new TimelinePatch(
                "1.0", PATCH_ID, PRODUCT_ID, BASE_REV, BASE_DIGEST, BASE_REV,
                TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(
                        new TimelinePatchOperation.AddTrack("op1", track, 0),
                        new TimelinePatchOperation.AddTrack("op1", track, 1)),
                null, null);

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isFailure());
        assertEquals(PatchErrorCode.TIMELINE_PATCH_CONFLICTING_OPERATIONS,
                ((PatchApplicationResult.Failure) result).errors().get(0).code());
    }

    @Test
    @DisplayName("Add duplicate track ID rejected")
    void addDuplicateTrackId() {
        TimelineDocument base = documentWithTrack("track-1");
        TimelineTrack track = new TimelineTrack("track-1", "V1", TrackType.VIDEO, List.of());
        TimelinePatch patch = patch(new TimelinePatchOperation.AddTrack("op1", track, 0));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isFailure());
        assertEquals(PatchErrorCode.TIMELINE_PATCH_TARGET_ALREADY_EXISTS,
                ((PatchApplicationResult.Failure) result).errors().get(0).code());
    }

    @Test
    @DisplayName("Remove non-existent track rejected")
    void removeNonExistentTrack() {
        TimelineDocument base = emptyDocument();
        TimelinePatch patch = patch(new TimelinePatchOperation.RemoveTrack("op1", "track-nonexistent"));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isFailure());
        assertEquals(PatchErrorCode.TIMELINE_PATCH_TARGET_NOT_FOUND,
                ((PatchApplicationResult.Failure) result).errors().get(0).code());
    }

    @Test
    @DisplayName("Invalid position rejected")
    void invalidPosition() {
        TimelineDocument base = emptyDocument();
        TimelineTrack track = new TimelineTrack("track-1", "V1", TrackType.VIDEO, List.of());
        TimelinePatch patch = patch(new TimelinePatchOperation.AddTrack("op1", track, -1));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isFailure());
        assertEquals(PatchErrorCode.TIMELINE_PATCH_POSITION_INVALID,
                ((PatchApplicationResult.Failure) result).errors().get(0).code());
    }

    @Test
    @DisplayName("Precondition mismatch rejected")
    void preconditionMismatch() {
        TimelineDocument base = documentWithTrack("track-1");
        TimelinePatch patch = patch(new TimelinePatchOperation.UpdateTrackProperty("op1", "track-1", "name", "Wrong Name", "New Name"));

        PatchApplicationResult result = TimelinePatchEngine.apply(base, patch);

        assertTrue(result.isFailure());
    }

    @Test
    @DisplayName("Deterministic: same base + patch = same result")
    void deterministic() {
        TimelineDocument base = documentWithTrack("track-1");
        TimelineTrack track = new TimelineTrack("track-2", "V2", TrackType.VIDEO, List.of());
        TimelinePatch patch = patch(new TimelinePatchOperation.AddTrack("op1", track, 1));

        PatchApplicationResult result1 = TimelinePatchEngine.apply(base, patch);
        PatchApplicationResult result2 = TimelinePatchEngine.apply(base, patch);

        assertTrue(result1.isSuccess());
        assertTrue(result2.isSuccess());
        assertEquals(
                ((PatchApplicationResult.Success) result1).document().getTracks().size(),
                ((PatchApplicationResult.Success) result2).document().getTracks().size());
    }

    @Test
    @DisplayName("No mutation of input document")
    void noMutation() {
        TimelineDocument base = documentWithTrack("track-1");
        TimelineTrack track = new TimelineTrack("track-2", "V2", TrackType.VIDEO, List.of());
        TimelinePatch patch = patch(new TimelinePatchOperation.AddTrack("op1", track, 1));

        TimelinePatchEngine.apply(base, patch);

        assertEquals(1, base.getTracks().size());
        assertEquals("track-1", base.getTracks().get(0).trackId());
    }

    // ==================== Helpers ====================

    private TimelineDocument emptyDocument() {
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(), TimelineMetadata.empty());
    }

    private TimelineDocument documentWithTrack(String trackId) {
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack(trackId, "Video 1", TrackType.VIDEO, List.of())),
                TimelineMetadata.empty());
    }

    private TimelineDocument documentWithTrackAndClip(String trackId, TimelineClip clip) {
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack(trackId, "Video 1", TrackType.VIDEO, List.of(clip))),
                TimelineMetadata.empty());
    }

    private TimelinePatch patch(TimelinePatchOperation... operations) {
        return new TimelinePatch("1.0", PATCH_ID, PRODUCT_ID, BASE_REV, BASE_DIGEST, BASE_REV,
                TimelineDocument.CURRENT_SCHEMA_VERSION, List.of(operations), null, null);
    }
}