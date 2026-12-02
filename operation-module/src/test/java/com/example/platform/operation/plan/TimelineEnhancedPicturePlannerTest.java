package com.example.platform.operation.plan;

import com.example.platform.operation.operation.*;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.*;
import com.example.platform.timeline.semantics.selection.SelectionSpec;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimelineEnhancedPicturePlannerTest {
    private final TimelineClip first = clip("first", "0", "3/4", "0", "3/4");
    private final TimelineClip second = clip("second", "3/4", "3/2", "3/8", "9/8");
    private final TimelineDocument base = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
            List.of(new TimelineTrack("video", "Video", TrackType.VIDEO, List.of(first, second))), TimelineMetadata.empty());

    @Test void rebasesOnlyTheSecondBindingWithoutChangingPlacementOrAudio() {
        var candidate = plan("3/8").candidateTimeline();
        var replacement = candidate.getTracks().getFirst().clips().getLast();
        assertEquals(first, candidate.getTracks().getFirst().clips().getFirst());
        assertEquals("derivative", replacement.getArtifactId());
        assertEquals("s1", replacement.getMediaStreamId());
        assertEquals(second.getStartTime(), replacement.getStartTime());
        assertEquals(second.getEndTime(), replacement.getEndTime());
        assertEquals(MediaTime.ZERO, replacement.getTrimStart());
        assertEquals(MediaTime.parse("3/4"), replacement.getTrimEnd());
        assertEquals(base.getAudioMix(), candidate.getAudioMix());
        assertEquals(MediaTime.parse("1/8"), plan("1/4").candidateTimeline().getTracks().getFirst().clips().getLast().getTrimStart());
    }

    @Test void rejectsRebasingAPlacementBeforeTheCertifiedOrigin() {
        assertThrows(PlanException.class, () -> plan("1/2"));
    }

    private static TimelineClip clip(String id, String start, String end, String sourceStart, String sourceEnd) {
        return new TimelineClip(id, "original", "s0", "original", "a".repeat(64),
                MediaTime.parse(start), MediaTime.parse(end), MediaTime.parse(sourceStart), MediaTime.parse(sourceEnd),
                "MEDIA_STREAM", ConstantRateTemporalMapping.identity());
    }

    private OperationPlan plan(String origin) {
        var def = OperationDefinition.V3.REPLACE_SHOT_RENDITION;
        var pins = new OperationParameters.ReplaceShotRenditionParameters("1".repeat(64), "original", "a".repeat(64), "s0",
                "derivative", "b".repeat(64), "s1", "a65b366c-de4d-409d-bfad-4d42423918b0", origin);
        var target = new OperationTargetRequest.ClipSelectionTargetRequest("project",
                new SelectionSpec.ExplicitObjectSelection(List.of(TimelineClipId.of("second"))), SelectionSpec.ExpansionPolicy.EXACT);
        var hash = new TimelineContentDigester().digest(base);
        var request = new OperationRequest(def.definitionId(), def.version(), target, pins, "base", hash, null);
        return new OperationPlanner().plan(OperationRequestResolver.resolve(request,
                new OperationRequestResolver.OperationBaseContext("base", hash, base, "project")), "base", base);
    }
}
