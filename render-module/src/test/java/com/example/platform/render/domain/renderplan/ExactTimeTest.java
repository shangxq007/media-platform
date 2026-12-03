package com.example.platform.render.domain.renderplan;

import com.example.platform.shared.time.FrameRate;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.example.platform.timeline.semantics.temporal.FreezeTemporalMapping;
import com.example.platform.timeline.semantics.temporal.PlaybackDirection;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * E. Exact time (brief §13E): no double anywhere. DECODE sample window exactly
 * matches the extent-derived window using MediaTime equality.
 */
class ExactTimeTest {

    @Test
    void fullExtentWindowIsExact() {
        RenderPlanner planner = new DefaultRenderPlanner();
        RenderPlanningResult result = planner.plan(TestPlans.canonicalInput());
        RenderNode decode = firstDecode(result);
        RenderSampleWindow window = decode.requiredSampleWindow().orElseThrow();
        assertEquals(MediaTime.ofRational(0, 1), window.start());
        assertEquals(MediaTime.ofRational(2, 1), window.end());
    }

    @Test
    void subExtentWindowIsExact() {
        // extent [0/1, 2/3) at 30/1 -> sample window exact 0/1..2/3
        RenderPlanner planner = new DefaultRenderPlanner();
        RenderRequest req = TestPlans.renderRequest();
        RenderRequest sub = new RenderRequest(req.id(),
                new RenderExtent(MediaTime.ofRational(0, 1), MediaTime.ofRational(2, 3), FrameRate.of(30, 1)),
                req.outputs());
        RenderPlanningInput input = new RenderPlanningInput(
                TestPlans.verifiedAuthoredSnapshot(), sub,
                new SourceResolutionInput(Map.of(TestPlans.artifactId(), RenderSourceResolutionState.RESOLVED)),
                TestPlans.fullCapabilityContext());
        RenderPlanningResult result = planner.plan(input);
        RenderNode decode = firstDecode(result);
        RenderSampleWindow window = decode.requiredSampleWindow().orElseThrow();
        assertEquals(MediaTime.ofRational(0, 1), window.start());
        assertEquals(MediaTime.ofRational(2, 3), window.end());
    }

    @Test
    void forwardRetimeProjectsNonzeroTrimAndCroppedExtent() {
        var existing = TestPlans.reverseTimelineClip();
        var clip = new com.example.platform.timeline.canonical.TimelineClip(
                existing.getClipId().value(), existing.getMediaAssetId(), existing.getMediaStreamId(),
                existing.getArtifactId(), existing.getContentDigest(),
                MediaTime.ofRational(1, 1), MediaTime.ofRational(5, 1),
                MediaTime.ofRational(2, 1), MediaTime.ofRational(8, 1), "MEDIA_STREAM",
                ConstantRateTemporalMapping.of(3, 2, PlaybackDirection.FORWARD));
        var original = TestPlans.renderRequest();
        var range = new RenderRequest(original.id(),
                new RenderExtent(MediaTime.ofRational(5, 2), MediaTime.ofRational(19, 4), FrameRate.of(24, 1)),
                original.outputs());
        var result = new DefaultRenderPlanner().plan(new RenderPlanningInput(
                TestPlans.verifiedAuthoredSnapshotWithClip(clip, TestPlans.audioMix()), range,
                new SourceResolutionInput(Map.of(TestPlans.artifactId(), RenderSourceResolutionState.RESOLVED)),
                TestPlans.fullCapabilityContext()));
        var window = firstDecode(result).requiredSampleWindow().orElseThrow();
        assertEquals(MediaTime.ofRational(17, 4), window.start());
        assertEquals(MediaTime.ofRational(61, 8), window.end());
        assertEquals(new MediaClip.Rational(3, 2), window.sourceRate());
        assertTrue(window.audioTrim().isEmpty(), "the picture has no audio interpolation boundary");
        var embedded = result.plan().nodes().stream()
                .filter(node -> node.operationKey().equals("audio-decode"))
                .findFirst().orElseThrow().requiredSampleWindow().orElseThrow();
        assertEquals(window.start(), embedded.start());
        assertEquals(window.end(), embedded.end());
        assertEquals(window.sourceRate(), embedded.sourceRate());
        var authored = embedded.audioTrim().orElseThrow();
        assertEquals(MediaTime.ofRational(2, 1), authored.start());
        assertEquals(MediaTime.ofRational(8, 1), authored.end());
    }

    @Test
    void reverseMappingYieldsSameWindow() {
        // ConstantRate REVERSE -> same exact window (direction only changes sample order)
        RenderPlanner planner = new DefaultRenderPlanner();
        RenderRequest req = TestPlans.renderRequest();
        RenderPlanningInput input = new RenderPlanningInput(
                TestPlans.verifiedAuthoredSnapshotWithClip(TestPlans.reverseTimelineClip()),
                req,
                new SourceResolutionInput(Map.of(TestPlans.artifactId(), RenderSourceResolutionState.RESOLVED)),
                TestPlans.fullCapabilityContext());
        RenderPlanningResult result = planner.plan(input);
        RenderNode decode = firstDecode(result);
        RenderSampleWindow window = decode.requiredSampleWindow().orElseThrow();
        assertEquals(MediaTime.ofRational(0, 1), window.start());
        assertEquals(MediaTime.ofRational(2, 1), window.end());
        assertEquals(PlaybackDirection.REVERSE, window.direction());
        assertTrue(window.mappedPresentation());
    }

    @Test
    void freezeMappingYieldsPointWindow() {
        RenderRequest req = TestPlans.renderRequest();
        RenderPlanner planner = new DefaultRenderPlanner();
        RenderPlanningInput input = new RenderPlanningInput(
                TestPlans.verifiedAuthoredSnapshotWithClip(TestPlans.freezeTimelineClip()),
                req,
                new SourceResolutionInput(Map.of(TestPlans.artifactId(), RenderSourceResolutionState.RESOLVED)),
                TestPlans.fullCapabilityContext());
        RenderPlanningResult result = planner.plan(input);
        RenderNode decode = firstDecode(result);
        RenderSampleWindow window = decode.requiredSampleWindow().orElseThrow();
        assertTrue(window.isFreezePoint(), "freeze -> point window");
        assertEquals(window.start(), window.end(), "point window [p,p]");
        assertTrue(window.holdDuration().orElseThrow().isGreaterThan(MediaTime.ZERO));
    }

    private RenderNode firstDecode(RenderPlanningResult result) {
        return result.plan().nodes().stream()
                .filter(n -> n.kind() instanceof RenderNodeKind.Decode)
                .findFirst().orElseThrow();
    }

    private MediaClip reverseClip(MediaClip clip) {
        ConstantRateTemporalMapping rev = ConstantRateTemporalMapping.of(1, 1, PlaybackDirection.REVERSE);
        return new MediaClip(clip.clipId(), clip.trackId(), clip.timelineRange(), clip.sourceRange(),
                rev, clip.sourceBinding());
    }

    private MediaClip freezeClip(MediaClip clip) {
        FreezeTemporalMapping freeze = new FreezeTemporalMapping(MediaTime.ofRational(1, 1));
        return new MediaClip(clip.clipId(), clip.trackId(), clip.timelineRange(), clip.sourceRange(),
                freeze, clip.sourceBinding());
    }
}
