package com.example.platform.render.domain.renderplan;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SingleClipCompositeTimingTest {
    @Test
    void singleClipsTouchingOrOutsideTheExportDoNotCreateEmptyOrNegativeWindows() {
        var base = TestPlans.canonicalInput();
        for (var clip : java.util.List.of(TestPlans.canonicalTimelineClip(), TestPlans.freezeTimelineClip())) {
            var snapshot = TestPlans.verifiedAuthoredSnapshotWithClip(clip);
            for (int start : java.util.List.of(2, 3)) {
                var extent = new RenderExtent(com.example.platform.shared.time.MediaTime.ofRational(start, 1),
                        com.example.platform.shared.time.MediaTime.ofRational(start + 1, 1),
                        base.request().extent().frameRate());
                var request = new RenderRequest(base.request().id(), extent, base.request().outputs());
                var input = new RenderPlanningInput(snapshot, request, base.resolution(), base.capabilities());
                var result = new DefaultRenderMaterializer().materialize(input);
                assertThat(result.nodes()).isEmpty();
                assertThat(result.edges()).isEmpty();
                assertThat(result.diagnostics()).extracting(RenderPlanningDiagnostic::code)
                        .containsExactly(RenderPlanningDiagnosticCode.MATERIALIZATION_FAILED);
            }
        }
    }

    @Test
    void singleClipHasTimedCompositeCoverage() {
        var base = TestPlans.canonicalInput();
        var video = TestPlans.verifiedAuthoredSnapshotWithClip(TestPlans.canonicalTimelineClip());
        var input = new RenderPlanningInput(video, base.request(), base.resolution(), base.capabilities());
        var result = new DefaultRenderMaterializer().materialize(input);
        var composite = result.nodes().stream()
                .filter(n -> n.kind() instanceof RenderNodeKind.Composite)
                .findFirst().orElseThrow();
        assertThat(result.edges()).anyMatch(edge -> edge.consumerId().equals(composite.id())
                && edge.dependency() instanceof RenderDependency.TimedCompositeInput timing
                && timing.start().equals(input.request().extent().start())
                && timing.end().equals(input.request().extent().end()));
    }

    @Test
    void embeddedAudioRequiresBothTimedTrackInputsOnTheComposite() {
        var input = TestPlans.canonicalInput();
        var result = new DefaultRenderMaterializer().materialize(input);
        var composite = result.nodes().stream().filter(n -> n.kind() instanceof RenderNodeKind.Composite)
                .findFirst().orElseThrow();
        var tracks = result.edges().stream().filter(e -> e.consumerId().equals(composite.id()))
                .map(RenderDependencyEdge::dependency)
                .filter(RenderDependency.TimedTrackInput.class::isInstance)
                .map(RenderDependency.TimedTrackInput.class::cast)
                .toList();
        assertThat(tracks).extracting(RenderDependency.TimedTrackInput::audio)
                .containsExactlyInAnyOrder(false, true);
        assertThat(tracks).allSatisfy(track -> {
            assertThat(track.start()).isEqualTo(input.request().extent().start());
            assertThat(track.end()).isEqualTo(input.request().extent().end());
        });
    }
}
