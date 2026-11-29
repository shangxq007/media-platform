package com.example.platform.render.domain.renderplan;

import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.*;
import com.example.platform.timeline.canonicalmodel.CanonicalTransition;
import com.example.platform.timeline.canonicalmodel.VerticalPushDirection;
import com.example.platform.timeline.canonicalmodel.WipeCurve;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MultiClipMaterializationTest {
    @Test void connectsEveryVisibleClipWithExactTimingAndMaterializedOutputs() {
        var red = new TimelineClip("red", "asset-red", "stream-red", "artifact-red", "a".repeat(64),
                MediaTime.ZERO, MediaTime.ofRational(1, 2), MediaTime.ZERO, MediaTime.ofRational(1, 2), "MEDIA_STREAM");
        var blue = new TimelineClip("blue", "asset-blue", "stream-blue", "artifact-blue", "b".repeat(64),
                MediaTime.ofRational(1, 1), MediaTime.ofRational(2, 1), MediaTime.ZERO, MediaTime.ofRational(1, 1), "MEDIA_STREAM");
        var doc = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("track", "Video", TrackType.VIDEO, List.of(red, blue))), TimelineMetadata.empty());
        var digester = new TimelineContentDigester();
        var snapshot = TestPlans.effectSnapshot(List.of(), List.of());
        var revision = TestPlans.revisionWithContext(doc, digester.digest(doc), snapshot);
        var verified = VerifiedTimelineRevisionFactory.verified(revision, digester);
        var base = TestPlans.inputWithTimeline(verified);
        var input = new RenderPlanningInput(base.authoredSnapshot(), base.request(),
                new SourceResolutionInput(java.util.Map.of(
                        new com.example.platform.shared.identity.ArtifactId("artifact-red"), RenderSourceResolutionState.RESOLVED,
                        new com.example.platform.shared.identity.ArtifactId("artifact-blue"), RenderSourceResolutionState.RESOLVED)),
                base.capabilities());
        var result = new DefaultRenderMaterializer().materialize(input);
        assertTrue(new DefaultRenderPlanner().plan(input).diagnostics().stream()
                .noneMatch(diagnostic -> diagnostic.severity() == RenderDiagnosticSeverity.ERROR));
        var timed = result.edges().stream().map(RenderDependencyEdge::dependency)
                .filter(RenderDependency.TimedCompositeInput.class::isInstance)
                .map(RenderDependency.TimedCompositeInput.class::cast).toList();
        assertEquals(2, timed.size());
        assertTrue(timed.contains(new RenderDependency.TimedCompositeInput(MediaTime.ZERO, MediaTime.ofRational(1, 2))));
        assertTrue(timed.contains(new RenderDependency.TimedCompositeInput(MediaTime.ofRational(1, 1), MediaTime.ofRational(2, 1))));
        assertEquals(2, result.nodes().stream().filter(node -> node.kind() instanceof RenderNodeKind.Decode)
                .filter(node -> node.artifactReferences().stream().anyMatch(RenderArtifactReference.IntermediateArtifactExpectation.class::isInstance)).count());
        assertEquals(1, result.nodes().stream().filter(node -> node.kind() instanceof RenderNodeKind.Composite).count());
    }

    @Test void preservesAnOffGridPushEndAndSourceHandleInFullAndCroppedPlans() {
        var cut = MediaTime.parse("3/1");
        var end = MediaTime.parse("97/24");
        for (var extent : List.of(new RenderExtent(MediaTime.ZERO, MediaTime.parse("5/1"), FrameRate.of(60, 1)),
                new RenderExtent(MediaTime.parse("7/2"), MediaTime.parse("9/2"), FrameRate.of(60, 1)))) {
            var plan = new DefaultRenderPlanner().plan(pushInput(cut, extent));
            assertTrue(plan.diagnostics().stream().noneMatch(d -> d.severity() == RenderDiagnosticSeverity.ERROR),
                    () -> plan.diagnostics().toString());
            var timed = plan.graph().edges().stream().map(RenderDependencyEdge::dependency)
                    .filter(RenderDependency.TimedTrackInput.class::isInstance)
                    .map(RenderDependency.TimedTrackInput.class::cast).toList();
            var outgoing = timed.stream().filter(t -> t.outgoingWipeDuration().equals(MediaTime.parse("25/24")))
                    .findFirst().orElseThrow();
            assertEquals(extent.start(), outgoing.start());
            assertEquals(end, outgoing.end());
            assertEquals(end, outgoing.authoredEnd());
            assertEquals(RenderDependency.WipeDirection.PUSH_DOWN, outgoing.outgoingWipeDirection());
            assertEquals(RenderDependency.WipeCurve.SMOOTHSTEP, outgoing.outgoingWipeCurve());
            var incoming = timed.stream().filter(t -> t.dissolve().isPresent()).findFirst().orElseThrow();
            assertEquals(cut, incoming.authoredStart());
            assertEquals(MediaTime.parse("25/24"), incoming.dissolve().orElseThrow().duration());
            var decode = plan.graph().nodes().stream().filter(n -> n.kind() instanceof RenderNodeKind.Decode)
                    .filter(n -> n.id().value().contains("red")).findFirst().orElseThrow();
            assertEquals(new RenderSampleWindow(extent.start(), end, extent.frameRate()),
                    decode.requiredSampleWindow().orElseThrow());
        }
    }

    @Test void stillRejectsAnOffGridAuthoredCutOrOutputExtent() {
        var rate = FrameRate.of(60, 1);
        var end = MediaTime.parse("5/1");
        var offGrid = MediaTime.parse("73/24");
        var cases = List.of(
                pushInput(offGrid, new RenderExtent(MediaTime.ZERO, end, rate)),
                pushInput(MediaTime.parse("3/1"), new RenderExtent(MediaTime.parse("1/24"), end, rate)));
        for (var input : cases) {
            var result = new DefaultRenderMaterializer().materialize(input);
            assertTrue(result.diagnostics().stream().anyMatch(d -> d.code() == RenderPlanningDiagnosticCode.PLANNING_UNSUPPORTED
                    && d.severity() == RenderDiagnosticSeverity.ERROR));
        }
    }

    private static RenderPlanningInput pushInput(MediaTime cut, RenderExtent extent) {
        var end = MediaTime.parse("5/1");
        var red = new TimelineClip("red", "asset-red", "stream-red", "artifact-red", "a".repeat(64),
                MediaTime.ZERO, cut, MediaTime.ZERO, cut, "MEDIA_STREAM");
        var blue = new TimelineClip("blue", "asset-blue", "stream-blue", "artifact-blue", "b".repeat(64),
                cut, end, MediaTime.ZERO, end.subtract(cut), "MEDIA_STREAM");
        var push = CanonicalTransition.verticalPush("push", "red", "blue", MediaTime.parse("25/24"),
                VerticalPushDirection.DOWN, WipeCurve.SMOOTHSTEP);
        var doc = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("track", "Video", TrackType.VIDEO, List.of(red, blue))),
                TimelineMetadata.empty(), AudioMix.EMPTY, List.of(), List.of(), List.of(push), List.of());
        var digester = new TimelineContentDigester();
        var effects = TestPlans.effectSnapshot(List.of(), List.of());
        var revision = TestPlans.revisionWithContext(doc, digester.digest(doc), effects);
        var request = TestPlans.renderRequest();
        return new RenderPlanningInput(VerifiedRenderSemanticSnapshotFactory.verified(revision, digester, effects),
                new RenderRequest(request.id(), extent, request.outputs()),
                new SourceResolutionInput(Map.of(new ArtifactId("artifact-red"), RenderSourceResolutionState.RESOLVED,
                        new ArtifactId("artifact-blue"), RenderSourceResolutionState.RESOLVED)),
                TestPlans.fullCapabilityContext());
    }
}
