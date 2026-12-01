package com.example.platform.operation.application;

import com.example.platform.operation.application.GardenExpoRoughCutPlanner.Basis;
import com.example.platform.operation.application.GardenExpoRoughCutPlanner.Candidate;
import com.example.platform.operation.application.GardenExpoRoughCutPlanner.Constraints;
import com.example.platform.operation.application.GardenExpoRoughCutPlanner.Source;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.api.shotlabels.TimelineShotLabels.Label;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.example.platform.operation.application.GardenExpoRoughCutPlanner.assemble;
import static com.example.platform.operation.application.GardenExpoRoughCutPlanner.parseBrief;
import static org.junit.jupiter.api.Assertions.*;

class GardenExpoRoughCutPlannerTest {
    private static final String BRIEF = "做一条 60 秒的《方寸花里》园博会回顾，保留采访原声";
    private static final Basis PIN = new Basis("project", "base", "digest", 2);
    private static final List<Source> SOURCES = List.of(
            shot(Label.GARDEN_WIDE, "wide-b", 24, 31 * 24),
            shot(Label.INTERVIEW, "interview", 49, 21 * 24),
            shot(Label.GARDEN_WIDE, "wide-a", 48, 34 * 24),
            shot(Label.CHAPTER_OPENING, "opening", 48, 12 * 24));

    @Test void interpretsARestrictedBriefWithoutSilentlyDroppingAdditionalConstraints() {
        assertEquals(1440, parseBrief(BRIEF));
        assertEquals(1452, parseBrief(BRIEF.replace("60", "121/2")));
        assertEquals(0, parseBrief(BRIEF.replace("60", "301/5")));
        assertEquals(0, parseBrief(BRIEF + "，加上音乐"));
        assertEquals(0, parseBrief(BRIEF.replace("保留采访原声", "剪掉采访原声")));
        assertEquals(0, parseBrief(BRIEF.replace("60", "9/0")));
    }

    @Test void choosesAndTrimsFromExactUsedRangesPreservingTheEntireInterview() {
        var plan = plan(60, Map.of());
        assertTrue(plan.stageable());
        assertEquals(PIN, plan.basis());
        assertEquals("60/1", plan.duration());
        assertEquals("0", plan.shortfall());
        assertEquals(List.of("opening", "interview", "wide-a"), plan.shots().stream().map(s -> s.source().clipId()).toList());
        var audio = plan.shots().get(1);
        assertEquals(List.of("49/24", "553/24", "12/1", "33/1", "SOURCE_AUDIO_AT_UNITY"),
                List.of(audio.sourceIn(), audio.sourceOut(), audio.timelineIn(), audio.timelineOut(), audio.audio()));
        var ending = plan.shots().getLast();
        assertEquals(List.of("2/1", "29/1", "33/1", "60/1", "HARD_CUT"),
                List.of(ending.sourceIn(), ending.sourceOut(), ending.timelineIn(), ending.timelineOut(), ending.entry()));
    }

    @Test void competingChoiceAndChangedDurationReplanRatherThanReusingThePreviousRanges() {
        var changed = plan(61, Map.of(Label.GARDEN_WIDE, "wide-b"));
        assertTrue(changed.stageable());
        assertEquals("wide-b", changed.shots().getLast().source().clipId());
        assertEquals("29/1", changed.shots().getLast().sourceOut());
        assertEquals("61/1", changed.shots().getLast().timelineOut());
        var shortPlan = plan(70, Map.of(Label.GARDEN_WIDE, "wide-b"));
        assertFalse(shortPlan.stageable());
        assertEquals("64/1", shortPlan.duration());
        assertEquals("6/1", shortPlan.shortfall());
        assertTrue(shortPlan.replaceClipIds().isEmpty());
    }

    @Test void rejectsInvalidOrTooShortChoicesWithoutShorteningTheInterview() {
        assertFalse(plan(21, Map.of()).stageable());
        assertTrue(plan(21, Map.of()).shots().isEmpty());
        assertFalse(plan(60, Map.of(Label.INTERVIEW, "wide-a")).stageable());
    }

    @Test void preservesAnExactAudioBoundaryBetweenEditingGridFrames() {
        var in = MediaTime.ofTicks(576512, 48000);
        var out = MediaTime.ofTicks(27, 1);
        var duration = out.subtract(in);
        var interview = new Source(Label.INTERVIEW, new Candidate("right", "reel", "asset-right", "artifact-right",
                "digest", "stream", in.toString(), out.toString(), duration.toString()), in, duration);
        var plan = assemble(PIN, new Constraints("方寸花里", "60/1", 24, "PRESERVE_CONTIGUOUS_SOURCE_AUDIO"),
                60 * 24, List.of(SOURCES.getLast(), interview, SOURCES.get(2)),
                Map.of(), List.of(), List.of());
        assertTrue(plan.stageable());
        var shot = plan.shots().get(1);
        assertEquals("4504/375", shot.sourceIn());
        assertEquals("27/1", shot.sourceOut());
        assertEquals("12/1", shot.timelineIn());
        assertEquals("10121/375", shot.timelineOut());
    }

    private static GardenExpoRoughCutPlanner.Plan plan(int seconds, Map<Label, String> choices) {
        return assemble(PIN, new Constraints("方寸花里", seconds + "/1", 24, "PRESERVE_CONTIGUOUS_SOURCE_AUDIO"),
                seconds * 24L, SOURCES, choices, List.of("opening", "interview", "wide-a", "wide-b"), List.of());
    }

    private static Source shot(Label label, String clip, long in, long frames) {
        return new Source(label, new Candidate(clip, "reel", "asset-" + clip, "artifact-" + clip, "digest", "stream",
                at(in), at(in + frames), at(frames)), MediaTime.ofTicks(in, 24), MediaTime.ofTicks(frames, 24));
    }

    private static String at(long frames) {
        return MediaTime.ofRational(frames, 24).toString();
    }
}
