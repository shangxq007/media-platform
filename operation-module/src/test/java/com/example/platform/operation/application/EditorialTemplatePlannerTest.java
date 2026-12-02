package com.example.platform.operation.application;

import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.*;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static com.example.platform.operation.application.EditorialTemplatePlanner.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorialTemplatePlannerTest {
    static Definition fixture(String name) throws Exception {
        try (var in = EditorialTemplatePlannerTest.class.getResourceAsStream("/editorial-templates/" + name + ".v1.json")) {
            return new ObjectMapper().readValue(in, Definition.class);
        }
    }
    private static final List<TimelineClip> CLIPS = List.of(
            clip("opening", "0", "2", "14"), clip("talk", "12", "6", "27"),
            clip("wide", "33", "2", "36"), clip("other-wide", "67", "3", "34"));
    private static final List<String> IDS = List.of("CHAPTER_OPENING", "INTERVIEW", "GARDEN_WIDE");
    private static TimelineClip clip(String id, String start, String from, String until) {
        var location = exact(start);
        var in = exact(from);
        var out = exact(until);
        return new TimelineClip(id, "asset-" + id, "video-" + id, "artifact-" + id, "a".repeat(64),
                location, location.add(out.subtract(in)), in, out, "MEDIA_STREAM",
                ConstantRateTemporalMapping.identity(), List.of(), VideoTransform.IDENTITY);
    }
    private static MediaTime exact(String text) { return MediaTime.parse(text.contains("/") ? text : text + "/1"); }
    static Basis basis(Definition definition) {
        return new Basis("project", "revision", "hash", definition.id(), definition.version(), templateDigest(definition),
                definition.vocabulary().id(), definition.vocabulary().version(), definition.recipe(), 2);
    }
    private static BoundClip bound(TimelineClip clip) { return new BoundClip("track", clip); }
    private static Plan replay(Definition def, String duration, Map<String, ClipRef> choices, TimelineClip talk) {
        var inputs = Map.of(IDS.get(0), List.of(bound(CLIPS.getFirst())),
                IDS.get(1), List.of(bound(talk)), IDS.get(2), List.of(bound(CLIPS.get(2)), bound(CLIPS.getLast())));
        return assemble(basis(def), def, new TimelineTrack("track", "Reel", TrackType.VIDEO, CLIPS),
                select(def.slots(), inputs, choices), exact(duration), List.of());
    }

    @Test void fallbackReallocatesAndChecksAllResultingWindows() {
        var a = clip("a", "0", "6", "18");
        var b = clip("b", "12", "13", "16");
        var d = clip("d", "15", "7", "17");
        var e = clip("e", "25", "13", "23");
        var track = new TimelineTrack("track", "Reel", TrackType.VIDEO, List.of(a,b,d,e));
        var definition = new Definition(SCHEMA, ASSEMBLE, "test-selection", 1, "Test",
                new com.example.platform.timeline.api.shotlabels.EditorialVocabulary("test-roles",1,List.of(
                        new com.example.platform.timeline.api.shotlabels.EditorialVocabulary.Role("first","first"),
                        new com.example.platform.timeline.api.shotlabels.EditorialVocabulary.Role("second","second"))),
                new Reel(null,"1/1"), List.of(
                        new Slot("first",Pick.LONGEST_SAVED_RANGE,TimelineSourcePreflight.MediaRequirement.PICTURE_AND_EMBEDDED_AUDIO,
                                Audio.SOURCE_AUDIO_AT_UNITY,Length.FIT_TARGET),
                        new Slot("second",Pick.LONGEST_SAVED_RANGE,TimelineSourcePreflight.MediaRequirement.PICTURE_AND_EMBEDDED_AUDIO,
                                Audio.SOURCE_AUDIO_AT_UNITY,Length.FIT_TARGET)),null,null);
        var rejectedWindows = new java.util.LinkedHashSet<String>();
        var found = selectFitted(basis(definition),definition,track,
                Map.of("first",List.of(bound(a),bound(b)),"second",List.of(bound(d),bound(e))),Map.of(),exact("8"),
                List.of(),(bound,shot) -> {
                    if (shot.clipId().equals("a") && exact(shot.sourceOut()).compareTo(exact("8"))>0) {
                        rejectedWindows.add("a gap");
                        return "a gap";
                    }
                    if (shot.clipId().equals("d") && exact(shot.sourceOut()).compareTo(exact("11"))>0) {
                        rejectedWindows.add("d gap");
                        return "d gap";
                    }
                    return null;
                });
        assertEquals(List.of("b","e"),found.shots().stream().map(Shot::clipId).toList());
        assertEquals(List.of("16/1","18/1"),found.shots().stream().map(Shot::sourceOut).toList());
        assertEquals(java.util.Set.of("a gap", "d gap"), rejectedWindows);
        assertTrue(found.exclusions().isEmpty());
        assertEquals("8/1",found.duration());
        assertEquals(5,found.operations().size());
    }

    @Test void reconsidersAnEarlierPickWhenTheLaterRolesOnlyShotWouldCrossAGap() {
        var a = clip("a", "0", "0", "2");
        var b = clip("b", "2", "1", "6");
        var c = clip("c", "7", "6", "22");
        var d = clip("d", "23", "13", "24");
        var track = new TimelineTrack("track", "Reel", TrackType.VIDEO, List.of(a, b, c, d));
        var vocabulary = new com.example.platform.timeline.api.shotlabels.EditorialVocabulary("sequence-roles", 1,
                List.of(new com.example.platform.timeline.api.shotlabels.EditorialVocabulary.Role("lead", "Lead"),
                        new com.example.platform.timeline.api.shotlabels.EditorialVocabulary.Role("sound", "Sound")));
        var definition = new Definition(SCHEMA, ASSEMBLE, "sequence", 1, "Sequence", vocabulary,
                new Reel(null, "1/1"), List.of(
                        new Slot("lead", Pick.EARLIEST_ON_REEL, TimelineSourcePreflight.MediaRequirement.PICTURE_ONLY,
                                Audio.NO_SOURCE_AUDIO_ROUTE, Length.FIT_TARGET),
                        new Slot("sound", Pick.REQUIRE_CHOICE, TimelineSourcePreflight.MediaRequirement.PICTURE_AND_EMBEDDED_AUDIO,
                                Audio.SOURCE_AUDIO_AT_UNITY, Length.FIT_TARGET)), null, null);
        var inputs = Map.of("lead", List.of(bound(b), bound(a)), "sound", List.of(bound(c)));
        java.util.function.BiFunction<BoundClip, Shot, String> check = (bound, shot) ->
                shot.clipId().equals("c") && exact(shot.sourceOut()).compareTo(exact("3752/375")) > 0
                        ? "audio gap at 3752/375" : null;
        var automatic = selectFitted(basis(definition), definition, track, inputs, Map.of(), exact("8"), List.of(), check);
        assertEquals(List.of("b", "c"), automatic.shots().stream().map(Shot::clipId).toList());
        assertEquals(List.of("6/1", "9/1"), automatic.shots().stream().map(Shot::sourceOut).toList());
        assertEquals("8/1", automatic.duration());
        assertEquals("audio.gain.set", automatic.operations().getLast().definitionId());
        var pinned = selectFitted(basis(definition), definition, track, inputs, Map.of("lead", bound(a).ref()),
                exact("8"), List.of(), check);
        assertEquals(bound(a).ref(), pinned.roles().getFirst().selected());
        assertEquals(List.of("Requested sound source [6/1, 12/1) s · audio gap at 3752/375"), pinned.issues());
        assertEquals(pinned.issues(), pinned.exclusions());
        assertEquals(List.of("b"), pinned.roles().getFirst().candidates().stream().map(Candidate::clipId).toList());
        assertTrue(pinned.roles().getLast().candidates().isEmpty());
        assertTrue(pinned.operations().isEmpty());

        var ambiguous = selectFitted(basis(definition), definition, track,
                Map.of("lead", inputs.get("lead"), "sound", List.of(bound(d), bound(c))),
                Map.of(), exact("8"), List.of(), check);
        assertNull(ambiguous.roles().getLast().selected());
        assertEquals(List.of("c", "d"), ambiguous.roles().getLast().candidates().stream().map(Candidate::clipId).toList());
        assertTrue(ambiguous.operations().isEmpty());
    }

    @Test void successfulFitDoesNotExcludeAShotUsedInItsCoveredWindow() {
        var plan = fittedAvailabilityPlan(Pick.EARLIEST_ON_REEL, Map.of());
        assertEquals(List.of("b", "c"), plan.shots().stream().map(Shot::clipId).toList());
        assertEquals("9/1", plan.shots().getLast().sourceOut());
        assertEquals(List.of("prefix failure for unselected source"), plan.exclusions());
        assertEquals(List.of("b"), plan.roles().getFirst().candidates().stream().map(Candidate::clipId).toList());
    }

    @Test void aSingleDeliverableRequiredChoiceDoesNotAdvertiseTheInfeasibleAlternative() {
        var plan = fittedAvailabilityPlan(Pick.REQUIRE_CHOICE, Map.of());
        assertEquals(new ClipRef("track", "b"), plan.roles().getFirst().selected());
        assertEquals(List.of("b"), plan.roles().getFirst().candidates().stream().map(Candidate::clipId).toList());
        assertEquals("audio.gain.set", plan.operations().getLast().definitionId());
    }

    private static Plan fittedAvailabilityPlan(Pick pick, Map<String, ClipRef> choices) {
        var a = clip("a", "0", "0", "2");
        var b = clip("b", "2", "1", "6");
        var c = clip("c", "7", "6", "22");
        var vocab = new com.example.platform.timeline.api.shotlabels.EditorialVocabulary("scope-roles", 1,
                List.of(new com.example.platform.timeline.api.shotlabels.EditorialVocabulary.Role("lead", "Lead"),
                        new com.example.platform.timeline.api.shotlabels.EditorialVocabulary.Role("sound", "Sound")));
        var definition = new Definition(SCHEMA, ASSEMBLE, "scope-fit", 1, "Scope fit", vocab,
                new Reel(null, "1/1"), List.of(
                        new Slot("lead", pick, TimelineSourcePreflight.MediaRequirement.PICTURE_ONLY,
                                Audio.NO_SOURCE_AUDIO_ROUTE, Length.FIT_TARGET),
                        new Slot("sound", Pick.EARLIEST_ON_REEL, TimelineSourcePreflight.MediaRequirement.PICTURE_AND_EMBEDDED_AUDIO,
                                Audio.SOURCE_AUDIO_AT_UNITY, Length.FIT_TARGET)), null, null);
        return selectFitted(basis(definition), definition, new TimelineTrack("track", "Reel", TrackType.VIDEO, List.of(a, b, c)),
                Map.of("lead", List.of(bound(b), bound(a)), "sound", List.of(bound(c))), choices, exact("8"),
                List.of("prefix failure for unselected source"), (bound, shot) ->
                        shot.clipId().equals("c") && exact(shot.sourceOut()).compareTo(exact("3752/375")) > 0
                                ? "track / c · audio-stream · Missing source audio [3752/375, 12/1) s." : null);
    }

    @Test void foldsSavedRangesIntoSixtySecondSampleWithoutTrimmingRequiredSourceAudio() throws Exception {
        var def = fixture("garden-reel");
        var plan = replay(def, "60", Map.of(), CLIPS.get(1));
        assertEquals(List.of(), plan.issues());
        assertEquals("60/1", plan.duration());
        assertEquals("0", plan.shortfall());
        assertEquals(List.of("opening","talk","wide"), plan.shots().stream().map(Shot::clipId).toList());
        assertEquals(List.of("6/1","27/1","12/1","33/1",Audio.SOURCE_AUDIO_AT_UNITY),
                List.of(plan.shots().get(1).sourceIn(), plan.shots().get(1).sourceOut(), plan.shots().get(1).timelineIn(),
                        plan.shots().get(1).timelineOut(), plan.shots().get(1).audio()));
        assertEquals("29/1", plan.shots().getLast().sourceOut());
        assertEquals(List.of("timeline.delete","timeline.media-clip.add","timeline.media-clip.add","audio.gain.set","timeline.media-clip.add"),
                plan.operations().stream().map(TimelineOperationStep::definitionId).toList());
    }

    @Test void appliesAnExplicitAlternateAndReportsShortfallWithoutAnExecutableProposal() throws Exception {
        var def = fixture("garden-reel");
        var alternate = replay(def,"61",Map.of(IDS.getLast(), new ClipRef("track","other-wide")),CLIPS.get(1));
        assertEquals("other-wide", alternate.shots().getLast().clipId());
        assertEquals("31/1", alternate.shots().getLast().sourceOut());
        assertEquals("61/1", alternate.duration());
        var shortfall = replay(def,"75",Map.of(),CLIPS.get(1));
        assertEquals("67/1",shortfall.duration());
        assertEquals("8/1",shortfall.shortfall());
        assertTrue(shortfall.operations().isEmpty());
        assertTrue(replay(def, "21", Map.of(), CLIPS.get(1)).shots().isEmpty());
        assertTrue(replay(def, "60", Map.of(IDS.getLast(), new ClipRef("other","wide")), CLIPS.get(1)).operations().isEmpty());
    }

    @Test void preservesSampleClockBoundariesThatAreNotOnTheVideoGrid() throws Exception {
        var plan = replay(fixture("garden-reel"), "60", Map.of(), clip("talk","12","4504/375","27"));
        var shot = plan.shots().get(1);
        assertEquals("4504/375", shot.sourceIn());
        assertEquals("27/1", shot.sourceOut());
        assertEquals("10121/375", shot.timelineOut());
    }

    @Test void selectionAndRoutingPolicyChangeAreExplicitAndIndependentOfCoverage() throws Exception {
        var def = fixture("garden-reel");
        var slots = new java.util.ArrayList<>(def.slots());
        var prior = slots.get(1);
        slots.set(1, new Slot(prior.role(), prior.pick(), prior.mediaRequirement(), Audio.NO_SOURCE_AUDIO_ROUTE, prior.length()));
        var muted = new Definition(def.schema(),def.recipe(),def.id(),2,def.title(),def.vocabulary(),def.reel(),slots,null,null);
        var original = replay(def,"60",Map.of(),CLIPS.get(1));
        var noRoute = replay(muted,"60",Map.of(),CLIPS.get(1));
        assertNotEquals(templateDigest(def),templateDigest(muted));
        assertEquals(original.shots().stream().map(s->List.of(s.clipId(),s.sourceIn(),s.sourceOut(),s.mediaRequirement())).toList(),
                noRoute.shots().stream().map(s->List.of(s.clipId(),s.sourceIn(),s.sourceOut(),s.mediaRequirement())).toList());
        assertEquals(original.operations().stream().filter(s -> !s.definitionId().startsWith("audio.")).toList(), noRoute.operations());
        assertThrows(IllegalArgumentException.class, () -> positiveTime("not a duration"));
        assertThrows(IllegalArgumentException.class, () -> positiveTime("0"));
    }

    @Test void recapProposesOnExistingAdjacentCutsAndRequiresDisambiguation() throws Exception {
        var def = fixture("garden-cuts");
        var clips = List.of(clip("i","4","1","5"),clip("w","8","1","5"),clip("c","12","1","5"),clip("alternate","24","1","4"));
        var document = new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("track","Main",TrackType.VIDEO,clips)), TimelineMetadata.empty());
        var inputs = Map.of("INTERVIEW",List.of(bound(clips.getFirst()),bound(clips.getLast())),
                "GARDEN_WIDE",List.of(bound(clips.get(1))),"CHAPTER_OPENING",List.of(bound(clips.get(2))));
        var unresolved = EditorialTransitionRecipe.plan(document,def,basis(def),select(def.slots(),inputs,Map.of()));
        assertEquals("UNBOUND",unresolved.cuts().getFirst().outcome());
        assertEquals(1,unresolved.operations().size());
        var bound = EditorialTransitionRecipe.plan(document,def,basis(def),
                select(def.slots(),inputs,Map.of("INTERVIEW",new ClipRef("track","i"))));
        assertEquals(List.of("timeline.transition.cross-dissolve.create","timeline.transition.vertical-push.create"),
                bound.operations().stream().map(TimelineOperationStep::definitionId).toList());
        assertEquals("DOWN", bound.operations().getLast().parameters().get("direction"));
        var away = EditorialTransitionRecipe.plan(document,def,basis(def),
                select(def.slots(),inputs,Map.of("INTERVIEW",new ClipRef("track","alternate"))));
        assertEquals("NOT_A_SHARED_CUT",away.cuts().getFirst().outcome());
    }
}
