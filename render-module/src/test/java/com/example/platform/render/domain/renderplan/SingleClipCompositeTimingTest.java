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
        var input = TestPlans.canonicalInput();
        var result = new DefaultRenderMaterializer().materialize(input);
        var composite = result.nodes().stream()
                .filter(n -> n.kind() instanceof RenderNodeKind.Composite)
                .findFirst().orElseThrow();
        assertThat(result.edges()).anyMatch(edge -> edge.consumerId().equals(composite.id())
                && edge.dependency() instanceof RenderDependency.TimedCompositeInput);
    }
}
