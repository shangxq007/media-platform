package com.example.platform.timeline.app;
import com.example.platform.timeline.api.revision.TimelineSnapshotView;
import com.example.platform.timeline.api.serialization.InternalTimelineJson;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.platform.media.domain.identity.MediaAssetId;
import com.example.platform.media.domain.stream.MediaStreamId;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.shared.web.TenantContext;
import com.example.platform.timeline.adapter.TimelineRevisionRepository;
import com.example.platform.timeline.adapter.TimelineSnapshotService;
import com.example.platform.timeline.canonicalmodel.TimelineCandidate;
import com.example.platform.timeline.diff.application.TimelinePatchApplier;
import com.example.platform.timeline.diff.application.TimelinePatchApplicationResult;
import com.example.platform.timeline.diff.application.TimelinePatchApplicationStatus;
import com.example.platform.timeline.diff.calculation.CanonicalTimelineClipSnapshot;
import com.example.platform.timeline.diff.calculation.CanonicalTimelineSnapshot;
import com.example.platform.timeline.diff.calculation.TimelineSnapshotConverter;
import com.example.platform.timeline.diff.merge.TimelineMergeConflictDetector;
import com.example.platform.timeline.diff.merge.plan.TimelineNonConflictingMergePlanner;
import com.example.platform.timeline.diff.merge.preview.TimelineMergePreviewService;
import com.example.platform.timeline.diff.TimelinePatch;
import com.example.platform.timeline.diff.TimelinePatchId;
import com.example.platform.timeline.diff.merge.TimelineMergeRequest;
import com.example.platform.timeline.diff.merge.TimelineMergeResult;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.timeline.semantics.clip.TimelineSourceBinding;
import com.example.platform.timeline.semantics.clip.TimelineSourceBindingCanonicalSemantics;
import com.example.platform.timeline.semantics.temporal.FreezeTemporalMapping;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import com.example.platform.timeline.canonicalmodel.TimelineClipEffect;
import com.example.platform.timeline.diff.TimelineRenderImpactLevel;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * CHECKPOINT_A Round 4 (R4-B): typed TimelineSourceBinding closure tests.
 *
 * <p>Proves the REAL typed semantic root
 * {@link MediaStreamSourceBinding} (implementing {@link TimelineSourceBinding})
 * survives: candidate → snapshot → diff → patch → production merge →
 * canonical serialized payload → reload. The flattened projection strings are
 * verified as DERIVED (never independent semantic authority): the typed object
 * comparison drives diff/merge, and exact ArtifactId + ContentDigest + source
 * range survive untouched.
 */
class CheckpointARound4SourceBindingClosureTest {

    private static final String PROJECT = "proj-sb";
    private static final String TENANT = "tenant-sb";

    private static final MediaStreamSourceBinding BINDING = new MediaStreamSourceBinding(
            new MediaAssetId("asset-1"),
            new MediaStreamId("stream-1"),
            new ArtifactId("art-1"),
            ContentDigest.sha256("a".repeat(64)),
            new MediaClip.TimeRange(MediaTime.ZERO, MediaTime.ofTicks(60, 30)));

    private static final MediaStreamSourceBinding OTHER_BINDING = new MediaStreamSourceBinding(
            new MediaAssetId("asset-1"),
            new MediaStreamId("stream-1"),
            new ArtifactId("art-2"),
            ContentDigest.sha256("b".repeat(64)),
            new MediaClip.TimeRange(MediaTime.ZERO, MediaTime.ofTicks(60, 30)));

    @Test
    void typedBindingSurvivesCandidateToSnapshot() {
        TimelineCandidate candidate = candidateWithBinding(BINDING);
        assertTrue(candidate.tracks().get(0).clips().get(0).sourceBinding()
                        instanceof MediaStreamSourceBinding,
                "candidate must carry the typed binding");
        CanonicalTimelineSnapshot snapshot =
                TimelineSnapshotConverter.toSnapshot(candidate, "r1");
        assertTrue(snapshot.tracks().get(0).clips().get(0).sourceBinding()
                        instanceof MediaStreamSourceBinding,
                "snapshot must carry the typed binding");
        assertEquals(BINDING, snapshot.tracks().get(0).clips().get(0).sourceBinding(),
                "typed binding must survive candidate → snapshot exactly");
    }

    @Test
    void placementDurationDoesNotRewriteThePinnedSourceWindow() {
        var end = MediaTime.ofTicks(2, 7);
        var pin = new MediaStreamSourceBinding(BINDING.mediaAssetId(), BINDING.mediaStreamId(),
                BINDING.artifactId(), BINDING.contentDigest(), new MediaClip.TimeRange(MediaTime.ZERO, end));
        var snapshot = TimelineSnapshotConverter.toSnapshot(candidateWithBinding(pin), "bounded");
        var clip = snapshot.tracks().getFirst().clips().getFirst();
        assertEquals(MediaTime.ofTicks(60, 30), clip.duration());
        assertEquals(end, clip.sourceDuration());
        var rebuilt = TimelineSnapshotConverter.toDocument(snapshot).getTracks().getFirst().clips().getFirst();
        assertEquals(end, rebuilt.getTrimEnd());
        assertEquals(pin.artifactId().value(), rebuilt.getArtifactId());
        assertEquals(pin.contentDigest().value(), rebuilt.getContentDigest());
    }

    @Test
    void contradictorySourceStartCannotChangeThePin() {
        var pin = new MediaStreamSourceBinding(BINDING.mediaAssetId(), BINDING.mediaStreamId(),
                BINDING.artifactId(), BINDING.contentDigest(),
                new MediaClip.TimeRange(MediaTime.ofTicks(2, 7), MediaTime.ofTicks(1, 1)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> TimelineSnapshotConverter.toSnapshot(candidateWithBinding(pin), "conflict"));
    }

    @Test
    void patchMovesBothSourceEndpointsAndPreservesThemAcrossRetime() {
        var range = new MediaClip.TimeRange(MediaTime.ofTicks(2, 7), MediaTime.ofTicks(30, 7));
        var moved = new MediaStreamSourceBinding(OTHER_BINDING.mediaAssetId(), OTHER_BINDING.mediaStreamId(),
                OTHER_BINDING.artifactId(), OTHER_BINDING.contentDigest(), range);
        var base = TimelineSnapshotConverter.toSnapshot(candidateWithBinding(BINDING), "r0");
        var after = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(moved, range.start(), 2, 2), "r1");
        var slower = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(moved, range.start(), 4, 1), "r2");
        assertPatchedPin(base, after, "r0", moved, TimelineRenderImpactLevel.PARTIAL_RERENDER);
        assertPatchedPin(after, slower, "r1", moved, TimelineRenderImpactLevel.FULL_RERENDER);
        assertPatchedPin(slower, base, "r2", BINDING, TimelineRenderImpactLevel.FULL_RERENDER);
    }

    @Test
    void isolatedReplacementsRetimeAndEffectsCannotReportNoRenderImpact() {
        var base = TimelineSnapshotConverter.toSnapshot(candidateWithBinding(BINDING), "r0");
        var replaced = TimelineSnapshotConverter.toSnapshot(candidateWithBinding(OTHER_BINDING), "r1");
        var timed = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(OTHER_BINDING, MediaTime.ZERO, 2, 1), "r2");
        var effects = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(OTHER_BINDING, MediaTime.ZERO, 2, 1,
                        List.of(new TimelineClipEffect("fx1", "blur", Map.of("radius", 3)))), "r3");
        assertPatchedPin(base, replaced, "r0", OTHER_BINDING, TimelineRenderImpactLevel.PARTIAL_RERENDER);
        assertPatchedPin(replaced, timed, "r1", OTHER_BINDING, TimelineRenderImpactLevel.PARTIAL_RERENDER);
        assertPatchedPin(timed, effects, "r2", OTHER_BINDING, TimelineRenderImpactLevel.PARTIAL_RERENDER);
    }

    private void assertPatchedPin(CanonicalTimelineSnapshot base, CanonicalTimelineSnapshot after,
                                  String revision, MediaStreamSourceBinding expected,
                                  TimelineRenderImpactLevel expectedImpact) {
        var diff = new com.example.platform.timeline.diff.calculation.CanonicalTimelineDiffCalculator()
                .calculate(base, after).diff();
        assertEquals(expectedImpact, diff.renderImpact().level());
        var ops = diff.operations();
        var result = new TimelinePatchApplier().apply(
                base, new TimelinePatch(new TimelinePatchId("range"), revision, ops, null, Map.of()));
        assertEquals(TimelinePatchApplicationStatus.APPLIED, result.status());
        var actual = result.patchedSnapshot().tracks().getFirst().clips().getFirst();
        var target = after.tracks().getFirst().clips().getFirst();
        assertEquals(target.duration(), actual.duration());
        assertEquals(target.temporalMapping(), actual.temporalMapping());
        assertEquals(expected, actual.sourceBinding());
        assertEquals(target.effects().stream().map(TimelineClipEffect::semanticFingerprint).toList(),
                actual.effects().stream().map(TimelineClipEffect::semanticFingerprint).toList());
        var clip = TimelineSnapshotConverter.toDocument(result.patchedSnapshot()).getTracks()
                .getFirst().clips().getFirst();
        assertEquals(expected.sourceRange().start(), clip.getTrimStart());
        assertEquals(expected.sourceRange().end(), clip.getTrimEnd());
        assertEquals(expected.artifactId().value(), clip.getArtifactId());
        assertEquals(expected.contentDigest().value(), clip.getContentDigest());
    }

    @Test
    void typedBindingSurvivesDiffPatchReload() {
        CanonicalTimelineSnapshot base = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(null), "r0");
        CanonicalTimelineSnapshot after = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(BINDING), "r1");
        var ops = new com.example.platform.timeline.diff.calculation.CanonicalTimelineDiffCalculator()
                .calculate(base, after).diff().operations();
        TimelinePatchApplicationResult result = new TimelinePatchApplier().apply(
                base, new TimelinePatch(new TimelinePatchId("p"), "r0", ops, null, Map.of()));
        assertEquals(TimelinePatchApplicationStatus.APPLIED, result.status());
        CanonicalTimelineClipSnapshot reloaded = result.patchedSnapshot().tracks().get(0).clips().get(0);
        assertTrue(reloaded.sourceBinding() instanceof MediaStreamSourceBinding,
                "patch must reconstruct the TYPED binding (no String-field narrowing)");
        assertEquals(BINDING.artifactId(), reloaded.sourceBinding() instanceof MediaStreamSourceBinding m
                ? m.artifactId() : null, "exact ArtifactId must survive");
        assertEquals(BINDING.contentDigest(), reloaded.sourceBinding() instanceof MediaStreamSourceBinding m
                ? m.contentDigest() : null, "exact ContentDigest must survive");
        assertEquals(BINDING.sourceRange(), reloaded.sourceBinding() instanceof MediaStreamSourceBinding m
                ? m.sourceRange() : null, "exact source range must survive");
    }

    @Test
    void differentBindingsProduceSemanticChangeIdenticalDoesNot() {
        CanonicalTimelineSnapshot base = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(BINDING), "r0");
        CanonicalTimelineSnapshot changed = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(OTHER_BINDING), "r1");
        var changedOps = new com.example.platform.timeline.diff.calculation.CanonicalTimelineDiffCalculator()
                .calculate(base, changed).diff().operations();
        assertTrue(changedOps.stream().anyMatch(o -> o.path().value().endsWith(".sourceSemantics")),
                "different MediaStreamSourceBinding must produce a semantic change");

        CanonicalTimelineSnapshot identical = TimelineSnapshotConverter.toSnapshot(
                candidateWithBinding(BINDING), "r2");
        var identicalOps = new com.example.platform.timeline.diff.calculation.CanonicalTimelineDiffCalculator()
                .calculate(base, identical).diff().operations();
        assertTrue(identicalOps.stream().noneMatch(o -> o.path().value().endsWith(".sourceSemantics")),
                "identical binding must NOT produce a semantic change");
    }

    @Test
    void typedBindingSurvivesProductionMergeAndReload() throws Exception {
        TenantContext.set(TENANT);
        // BASE: clip with BINDING; OURS: adds an independent effect edit while
        // keeping the SAME typed binding; THEIRS: unchanged — the real merge
        // materializes the effect change and the typed binding must survive
        // exactly through merge → canonical serialized payload → reload.
        String baseJson = payloadWithBinding(BINDING);
        String oursJson = payloadWithEffect(payloadWithBinding(BINDING));
        String theirsJson = payloadWithBinding(BINDING);

        TimelineMergeEngine engine = newEngine(baseJson, oursJson, theirsJson);
        TimelineMergeResult result = engine.mergeSemantic(TestTimelineMutationContexts.mergeRequest(
                PROJECT, TENANT, "base-rev", "src-rev", "tgt-rev", "u", "m"));
        assertEquals(TimelineMergeResult.MergeStatus.MERGED, result.status(),
                "merge must succeed: " + result.summary());

        // canonical serialized payload → reload
        var mergedDocument = TimelineDocumentJsonSerializer.deserialize(result.mergedPayloadJson());
        TimelineCandidate reloaded = TimelineDocumentCandidateMapper.map(PROJECT, mergedDocument);
        TimelineSourceBinding mergedBinding =
                reloaded.tracks().get(0).clips().get(0).sourceBinding();
        assertTrue(mergedBinding instanceof MediaStreamSourceBinding,
                "merged/reloaded clip must carry the typed binding");
        assertEquals(BINDING.artifactId(), ((MediaStreamSourceBinding) mergedBinding).artifactId());
        assertEquals(BINDING.contentDigest(), ((MediaStreamSourceBinding) mergedBinding).contentDigest());

        // wire shape: nested sourceBinding object with exact artifactId + digest
        var wireClip = mergedDocument.getTracks().getFirst().clips().getFirst();
        assertEquals("art-1", wireClip.getArtifactId());
        assertEquals("a".repeat(64), wireClip.getContentDigest());
        TenantContext.clear();
    }

    @Test
    void divergentBindingReplacementConflictsThroughRealEngine() throws Exception {
        TenantContext.set(TENANT);
        String baseJson = payloadWithBinding(BINDING);
        String oursJson = payloadWithBinding(OTHER_BINDING);
        String theirsJson = payloadWithBinding(
                new MediaStreamSourceBinding(new MediaAssetId("asset-1"),
                        new MediaStreamId("stream-1"), new ArtifactId("art-3"),
                        ContentDigest.sha256("c".repeat(64)),
                        new MediaClip.TimeRange(MediaTime.ZERO, MediaTime.ofTicks(60, 30))));
        TimelineMergeEngine engine = newEngine(baseJson, oursJson, theirsJson);
        TimelineMergeResult result = engine.mergeSemantic(TestTimelineMutationContexts.mergeRequest(
                PROJECT, TENANT, "base-rev", "src-rev", "tgt-rev", "u", "m"));
        assertEquals(TimelineMergeResult.MergeStatus.CONFLICTS, result.status(),
                "divergent binding replacement must conflict through the REAL engine");
        TenantContext.clear();
    }

    @Test
    void derivedProjectionIsNotIndependentAuthority() {
        // The flattened accessors are derived from the typed binding — they
        // cannot carry authority the typed binding lacks.
        CanonicalTimelineClipSnapshot clip = new CanonicalTimelineClipSnapshot(
                "c1", "ast-1", MediaTime.ofTicks(0, 30), MediaTime.ofTicks(60, 30),
                MediaTime.ofTicks(0, 30), MediaTime.ofTicks(60, 30), FrameRate.of(30, 1),
                List.of(), Map.of(), BINDING, null);
        assertEquals("MEDIA_STREAM", clip.sourceKind(), "sourceKind is derived from binding");
        assertEquals("stream-1", clip.mediaStreamId(), "mediaStreamId is derived from binding");
        assertEquals("art-1", clip.artifactId(), "artifactId is derived from binding");
        assertEquals("a".repeat(64), clip.contentDigest(), "contentDigest is derived from binding");
        // null binding → derived projections are null (no fabricated values)
        CanonicalTimelineClipSnapshot bare = new CanonicalTimelineClipSnapshot(
                "c1", "ast-1", MediaTime.ofTicks(0, 30), MediaTime.ofTicks(60, 30),
                MediaTime.ofTicks(0, 30), MediaTime.ofTicks(60, 30), FrameRate.of(30, 1),
                List.of(), Map.of(), (TimelineSourceBinding) null, null);
        assertNull(bare.sourceKind());
        assertNull(bare.mediaStreamId());
        assertNull(bare.artifactId());
        assertNull(bare.contentDigest());
    }

    @Test
    void bindingCanonicalCodecRoundTrip() {
        String encoded = TimelineSourceBindingCanonicalSemantics.encode(BINDING);
        TimelineSourceBinding decoded = TimelineSourceBindingCanonicalSemantics.decode(encoded);
        assertEquals(BINDING, decoded, "binding canonical codec round-trip must be lossless");
        assertTrue(TimelineSourceBindingCanonicalSemantics.localSemanticsEquals(BINDING, decoded));
    }

    // ── fixtures ──────────────────────────────────────────────────────────

    private TimelineCandidate candidateWithBinding(TimelineSourceBinding binding) {
        return candidateWithBinding(binding, MediaTime.ZERO, 2, 0);
    }

    private TimelineCandidate candidateWithBinding(TimelineSourceBinding binding, MediaTime start,
                                                    int seconds, int rate) {
        return candidateWithBinding(binding, start, seconds, rate, List.of());
    }

    private TimelineCandidate candidateWithBinding(TimelineSourceBinding binding, MediaTime start,
                                                    int seconds, int rate, List<TimelineClipEffect> effects) {
        TimelineCandidate.Clip clip = new TimelineCandidate.Clip(
                "c1", new com.example.platform.timeline.canonicalmodel.TimelineSourceRef("ast-1"),
                MediaTime.ZERO, start, MediaTime.ofTicks(seconds, 1),
                FrameRate.of(30, 1), effects, List.of(),
                rate == 0 ? null : ConstantRateTemporalMapping.of(rate, 1, PlaybackDirection.FORWARD), binding);
        return new TimelineCandidate("tl-1", PROJECT,
                com.example.platform.timeline.canonicalmodel.TimelineCanonicalProfile.CANONICAL_TIMELINE_FOUNDATION_V1,
                List.of(new TimelineCandidate.Track("v1", TimelineCandidate.TrackType.VIDEO, 0, null,
                        List.of(clip))),
                List.of(), List.of(), List.of(),
                com.example.platform.audio.domain.mix.AudioMix.empty(), List.of());
    }

    private String payloadWithEffect(String basePayload) throws Exception {
        ObjectNode root = (ObjectNode) InternalTimelineJson.parse(basePayload);
        ((ObjectNode) root.path("composition").path("tracks").path(0).path("clips").path(0))
                .set("effects", InternalTimelineJson.mapper().createArrayNode()
                        .add(InternalTimelineJson.mapper().createObjectNode()
                                .put("id", "fx1")
                                .put("effectKey", "blur")
                                .set("parameters", InternalTimelineJson.mapper().createObjectNode()
                                        .put("radius", 8))));
        return InternalTimelineJson.mapper().writeValueAsString(root);
    }

    private String payloadWithBinding(MediaStreamSourceBinding binding) throws Exception {
        ObjectMapper mapper = InternalTimelineJson.mapper();
        ObjectNode root = mapper.createObjectNode();
        root.put("schemaVersion", "1.0");
        root.put("id", "tl-sb");
        ObjectNode composition = root.putObject("composition");
        ArrayNode tracks = composition.putArray("tracks");
        ObjectNode track = tracks.addObject();
        track.put("id", "v1");
        track.put("type", "VIDEO");
        ArrayNode clips = track.putArray("clips");
        ObjectNode clip = clips.addObject();
        clip.put("id", "c1");
        clip.put("assetId", "asset-1");
        ObjectNode rate = mapper.createObjectNode();
        rate.put("num", 30);
        rate.put("den", 1);
        ObjectNode start = mapper.createObjectNode();
        start.put("frame", 0);
        start.set("rate", rate);
        ObjectNode duration = mapper.createObjectNode();
        duration.put("frame", 60);
        duration.set("rate", rate);
        ObjectNode timelineRange = mapper.createObjectNode();
        timelineRange.set("start", start);
        timelineRange.set("duration", duration);
        clip.set("timelineRange", timelineRange);
        ObjectNode sourceRange = mapper.createObjectNode();
        ObjectNode srcStart = mapper.createObjectNode();
        srcStart.put("frame", 0);
        srcStart.set("rate", rate);
        ObjectNode srcDuration = mapper.createObjectNode();
        srcDuration.put("frame", 60);
        srcDuration.set("rate", rate);
        sourceRange.set("start", srcStart);
        sourceRange.set("duration", srcDuration);
        clip.set("sourceRange", sourceRange);
        if (binding != null) {
            clip.set("sourceBinding",
                    TimelineSourceBindingCanonicalSemantics.canonicalValue(binding));
        }
        return mapper.writeValueAsString(root);
    }

    private TimelineMergeEngine newEngine(String basePayload, String srcPayload,
            String tgtPayload) throws Exception {
        basePayload = canonicalPayload(basePayload);
        srcPayload = canonicalPayload(srcPayload);
        tgtPayload = canonicalPayload(tgtPayload);
        ObjectMapper mapper = InternalTimelineJson.mapper();
        TimelineRevisionRepository repo = mock(TimelineRevisionRepository.class);
        TimelineSnapshotService snap = mock(TimelineSnapshotService.class);
        com.example.platform.timeline.app.TimelineRevisionRefMutation cur =
                mock(com.example.platform.timeline.app.TimelineRevisionRefMutation.class);
        when(repo.findOwnedById("base-rev", PROJECT, TENANT)).thenReturn(Optional.of(row("base-rev", "snap-b")));
        when(repo.findOwnedById("src-rev", PROJECT, TENANT)).thenReturn(Optional.of(row("src-rev", "snap-s")));
        when(repo.findOwnedById("tgt-rev", PROJECT, TENANT)).thenReturn(Optional.of(row("tgt-rev", "snap-t")));
        when(snap.findOwnedById(PROJECT, TENANT, "snap-b"))
                .thenReturn(Optional.of(info("snap-b", basePayload)));
        when(snap.findOwnedById(PROJECT, TENANT, "snap-s"))
                .thenReturn(Optional.of(info("snap-s", srcPayload)));
        when(snap.findOwnedById(PROJECT, TENANT, "snap-t"))
                .thenReturn(Optional.of(info("snap-t", tgtPayload)));
        when(repo.listOwnedByProject(PROJECT, TENANT, null, null, null, 500)).thenReturn(List.of());
        when(cur.currentHead(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn("tgt-rev");
        TimelineMergePreviewService pv = new TimelineMergePreviewService(new TimelineMergeConflictDetector());
        com.example.platform.timeline.app.TimelineArtifactPinValidator pinValidator =
                org.mockito.Mockito.mock(com.example.platform.timeline.app.TimelineArtifactPinValidator.class);
        // R5-C: the pin boundary runs unconditionally in the persistent merge
        // path — the test validator must answer VALID (pin validation itself is
        // exercised by the R5-C real-PG tests).
        org.mockito.Mockito.when(pinValidator.validate(org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(new com.example.platform.timeline.app.TimelineArtifactPinValidator.ValidationResult(true, java.util.List.of()));
        org.jooq.DSLContext dslMockChec0 = org.mockito.Mockito.mock(org.jooq.DSLContext.class);
        org.jooq.Configuration cfgdslMockChec0 = org.mockito.Mockito.mock(org.jooq.Configuration.class);
        org.jooq.DSLContext txDsldslMockChec0 = org.mockito.Mockito.mock(org.jooq.DSLContext.class, org.mockito.Answers.RETURNS_DEEP_STUBS);
        org.mockito.Mockito.when(cfgdslMockChec0.dsl()).thenReturn(txDsldslMockChec0);
        org.mockito.Mockito.when(dslMockChec0.transactionResult(org.mockito.ArgumentMatchers.<org.jooq.TransactionalCallable<Object>>any()))
                .thenAnswer(inv -> {
                    org.jooq.TransactionalCallable<Object> callable = inv.getArgument(0);
                    return callable.run(cfgdslMockChec0);
                });
        return new TimelineMergeEngine(repo, snap, org.mockito.Mockito.mock(TimelineRevisionSaveService.class), pv,
                new TimelineNonConflictingMergePlanner(pv), new TimelinePatchApplier(), mapper,
                pinValidator,
                org.mockito.Mockito.mock(com.example.platform.artifact.app.ArtifactPinService.class),
                dslMockChec0);
    }

    private TimelineRevisionRepository.RevisionRow row(String rev, String snapId) {
        return new TimelineRevisionRepository.RevisionRow(
                rev, PROJECT, TENANT, "base-rev", 1, snapId, 0, "h", "timeline-1.0",
                "merge", "u", null, "m", null, null, null, false, null, null,
                java.time.OffsetDateTime.now());
    }

    private TimelineSnapshotView info(String id, String payload) {
        return new TimelineSnapshotView(id, PROJECT, TENANT, payload, "timeline-1.0");
    }

    private static String canonicalPayload(String importPayload) {
        TimelineCandidate candidate = InternalTimelineCandidateAdapter.map(PROJECT, importPayload);
        var document = TimelineSnapshotConverter.toDocument(
                TimelineSnapshotConverter.toSnapshot(candidate, "fixture"));
        return TimelineDocumentJsonSerializer.serialize(document);
    }
}
