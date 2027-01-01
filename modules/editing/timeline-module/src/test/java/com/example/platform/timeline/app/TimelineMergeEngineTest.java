package com.example.platform.timeline.app;
import com.example.platform.timeline.api.revision.TimelineSnapshotView;
import com.example.platform.timeline.api.revision.TimelineMutationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.semantics.relationship.AlignmentId;
import com.example.platform.timeline.semantics.relationship.AlignmentRelationship;
import com.example.platform.timeline.semantics.relationship.SourceBaseline;
import com.example.platform.timeline.semantics.relationship.SourceUnitId;
import java.util.Set;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.diff.application.TimelinePatchApplier;
import com.example.platform.timeline.diff.merge.TimelineMergeRequest;
import com.example.platform.timeline.diff.merge.TimelineMergeResult;
import com.example.platform.timeline.diff.merge.plan.TimelineNonConflictingMergePlanner;
import com.example.platform.timeline.diff.merge.preview.TimelineMergePreviewService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TimelineMergeEngineTest {

    private static final String PROJECT = "project-1";
    private static final String TENANT = "tenant-1";
    private static final String BASE = "revision-base";
    private static final String SOURCE = "revision-source";
    private static final String TARGET = "revision-target";

    private TimelineRevisionRepository revisions;
    private TimelineSnapshotService snapshots;
    private TimelineRevisionSaveService saveService;
    private TimelineMergeEngine engine;
    private final com.example.platform.timeline.diff.merge.TimelineMergeConflictDetector detector =
            org.mockito.Mockito.spy(new com.example.platform.timeline.diff.merge.TimelineMergeConflictDetector());

    @BeforeEach
    void setUp() {
        revisions = mock(TimelineRevisionRepository.class);
        snapshots = mock(TimelineSnapshotService.class);
        saveService = mock(TimelineRevisionSaveService.class);
        var preview = new TimelineMergePreviewService(detector);
        engine = new TimelineMergeEngine(
                revisions,
                snapshots,
                saveService,
                new TimelineNonConflictingMergePlanner(preview),
                new TimelinePatchApplier(),
                mock(TimelineArtifactPinValidator.class),
                mock(com.example.platform.artifact.app.ArtifactPinService.class));
    }

    @Test
    void semanticMergeReturnsReloadableTimelineDocumentForSourceChange() {
        stubDocuments(document(0, 1_000), document(500, 1_000), document(0, 1_000));

        TimelineMergeResult result = engine.mergeSemantic(request());

        assertEquals(TimelineMergeResult.MergeStatus.MERGED, result.status());
        TimelineDocument reloaded = TimelineDocumentJsonSerializer.deserialize(
                result.mergedPayloadJson());
        assertEquals(MediaTime.ofMillis(500),
                reloaded.getTracks().getFirst().clips().getFirst().getStartTime());
    }

    @Test
    void persistentMergeLowersToSoleBoundaryWithTargetThenSourceParents() {
        TimelineDocument expected = document(500, 1_000);
        stubDocuments(document(0, 1_000), expected, document(0, 1_000));
        when(revisions.listOwnedByProject(PROJECT, TENANT, null, null, null, 500))
                .thenReturn(List.of());
        var persisted = mock(com.example.platform.timeline.version.TimelineRevision.class);
        when(persisted.revisionId()).thenReturn("revision-merge");
        when(saveService.saveMergeRevision(
                any(TimelineMutationContext.class), anyString(), anyString(), anyString(),
                any(TimelineDocument.class))).thenReturn(persisted);

        TimelineMergeResult result = engine.merge(request());

        assertEquals("revision-merge", result.mergedRevisionId());
        assertNotNull(TimelineDocumentJsonSerializer.deserialize(result.mergedPayloadJson()));
        verify(saveService).saveMergeRevision(
                org.mockito.ArgumentMatchers.eq(TestTimelineMutationContexts.user(
                        TENANT, PROJECT, "server-user")),
                org.mockito.ArgumentMatchers.eq(TARGET),
                org.mockito.ArgumentMatchers.eq(SOURCE),
                org.mockito.ArgumentMatchers.eq(BASE),
                org.mockito.ArgumentMatchers.argThat(document ->
                        TimelineDocumentJsonSerializer.serialize(document)
                                .equals(result.mergedPayloadJson())));
    }

    @Test
    void replacementWithDottedAlignmentIdSurvivesMergeAndReloadExactlyOnce() {
        var before = aligned("d1");
        var changed = aligned("d2");
        stubDocuments(before, changed, changed);

        var result = engine.mergeSemantic(request());

        assertEquals(TimelineMergeResult.MergeStatus.MERGED, result.status());
        var reloaded = TimelineDocumentJsonSerializer.deserialize(result.mergedPayloadJson());
        assertEquals(changed.getSemanticRelationships(), reloaded.getSemanticRelationships());
    }

    @Test
    void competingReplacementsOfOneAlignmentRequireResolution() {
        stubDocuments(aligned("d1"), aligned("d2"), aligned("d3"));
        assertEquals(TimelineMergeResult.MergeStatus.CONFLICTS, engine.mergeSemantic(request()).status());
    }

    private static TimelineDocument aligned(String derived) {
        var doc = document(0, 1_000);
        var alignment = new AlignmentRelationship(AlignmentId.of("align.1"),
                Set.of(SourceUnitId.of("s1")), Set.of(SourceUnitId.of(derived)),
                new SourceBaseline("rev-1", "digest-1"), List.of());
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION, doc.getTracks(),
                doc.getMetadata(), doc.getAudioMix(), List.of(alignment));
    }

    @Test
    void propertiesWithIdenticalDisplayStringsButDifferentKeysConflict() {
        var doc = document(0, 1_000);
        var one = new TimelineMetadata("", "", Map.of("a", "x, timelineDocument.property.b=y"));
        var two = new TimelineMetadata("", "", Map.of("a", "x", "b", "y"));
        stubDocuments(doc, new TimelineDocument(doc.getSchemaVersion(), doc.getTracks(), one),
                new TimelineDocument(doc.getSchemaVersion(), doc.getTracks(), two));
        assertEquals(TimelineMergeResult.MergeStatus.CONFLICTS, engine.mergeSemantic(request()).status());
    }

    @Test
    void emptyBranchesRunOneAnalysisAndDoNotSave() {
        var doc = document(0, 1_000);
        stubDocuments(doc, doc, doc);
        assertEquals(TimelineMergeResult.MergeStatus.NO_OP, engine.merge(request()).status());
        verify(detector).analyze(any(), any(), any());
        org.mockito.Mockito.verifyNoInteractions(saveService);
    }

    @Test
    void analysisFailureIsNotAnEmptyMerge() {
        var doc = document(0, 1_000);
        stubDocuments(doc, document(100, 1_000), doc);
        org.mockito.Mockito.doThrow(new IllegalStateException("internal detail"))
                .when(detector).analyze(any(), any(), any());
        assertEquals(TimelineMergeResult.MergeStatus.FAILED, engine.mergeSemantic(request()).status());
        assertEquals(TimelineMergeResult.MergeStatus.FAILED, engine.merge(request()).status());
        org.mockito.Mockito.verifyNoInteractions(saveService);
    }

    @Test
    void blockedTrackCannotBeSilentlySkippedWhileSavingSafeChanges() {
        var base = document(0, 1_000);
        var source = new TimelineDocument(base.getSchemaVersion(),
                List.of(new TimelineTrack("providerBindingPlanId", "Blocked", TrackType.VIDEO, List.of())),
                new TimelineMetadata("safe title", "", Map.of()));
        stubDocuments(base, source, base);
        assertEquals(TimelineMergeResult.MergeStatus.FAILED, engine.mergeSemantic(request()).status());
        assertEquals(TimelineMergeResult.MergeStatus.FAILED, engine.merge(request()).status());
        org.mockito.Mockito.verifyNoInteractions(saveService);
    }

    private void stubDocuments(
            TimelineDocument base, TimelineDocument source, TimelineDocument target) {
        stubRevision(BASE, "snapshot-base", base);
        stubRevision(SOURCE, "snapshot-source", source);
        stubRevision(TARGET, "snapshot-target", target);
    }

    private void stubRevision(String revisionId, String snapshotId, TimelineDocument document) {
        when(revisions.findOwnedById(revisionId, PROJECT, TENANT))
                .thenReturn(Optional.of(new TimelineRevisionRepository.RevisionRow(
                        revisionId, PROJECT, TENANT, null, 1, snapshotId, 0,
                        new com.example.platform.timeline.canonical.TimelineContentDigester().digest(document),
                        TimelineDocument.CURRENT_SCHEMA_VERSION, "test", "server-user",
                        null, null, null, null, null, false, null, null, OffsetDateTime.now())));
        when(snapshots.findOwnedById(PROJECT, TENANT, snapshotId))
                .thenReturn(Optional.of(new TimelineSnapshotView(
                        snapshotId, PROJECT, TENANT,
                        TimelineDocumentJsonSerializer.serialize(document),
                        TimelineDocument.CURRENT_SCHEMA_VERSION)));
    }

    private static TimelineMergeRequest request() {
        return TestTimelineMutationContexts.mergeRequest(
                PROJECT, TENANT, BASE, SOURCE, TARGET, "server-user", "merge");
    }

    private static TimelineDocument document(long startMillis, long durationMillis) {
        TimelineClip clip = new TimelineClip(
                "clip-1", null, null, null,
                MediaTime.ofMillis(startMillis), MediaTime.ofMillis(startMillis + durationMillis),
                MediaTime.ZERO, MediaTime.ofMillis(durationMillis), "MEDIA_STREAM");
        return new TimelineDocument(
                TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("track-1", "Video", TrackType.VIDEO, List.of(clip))),
                new TimelineMetadata("", "", Map.of()));
    }
}
