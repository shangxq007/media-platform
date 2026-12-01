package com.example.platform.operation.application;

import com.example.platform.operation.application.RoughCutTemplatePlanner.Definition;
import com.example.platform.operation.application.RoughCutTemplatePlanner.Slot;
import com.example.platform.operation.application.RoughCutTemplatePlanner.Vocabulary;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.semantics.effect.VideoTransform;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

import static com.example.platform.operation.application.RoughCutTemplatePlanner.*;
import static com.example.platform.operation.application.RoughCutTemplatePlanner.Audio.*;
import static com.example.platform.operation.application.RoughCutTemplatePlanner.Pick.*;
import static com.example.platform.operation.application.TimelineSourcePreflight.MediaRequirement.*;
import static org.junit.jupiter.api.Assertions.*;

class RoughCutTemplatePlannerTest {
    private static final Slot PERFORMANCE = new Slot("live-performance", EARLIEST_ON_REEL,
            PICTURE_AND_EMBEDDED_AUDIO, SOURCE_AUDIO_AT_UNITY);
    private static final Slot AUDIENCE = new Slot("audience-reaction", LONGEST_SAVED_RANGE,
            PICTURE_ONLY, NO_SOURCE_AUDIO_ROUTE);

    @Test void templateIdentityDependsOnOrderedPolicyAndExplicitVocabularyVersion() {
        var roles = List.of("live-performance", "audience-reaction");
        var vocabulary = new Vocabulary("concert", 2, roles);
        var first = template(vocabulary, List.of(PERFORMANCE, AUDIENCE));
        var digest = templateDigest(first);
        assertEquals(64, digest.length());
        assertEquals(digest, templateDigest(template(new Vocabulary("concert", 2, roles.reversed()), first.slots())));
        assertNotEquals(digest, templateDigest(template(vocabulary, first.slots().reversed())));
        assertNotEquals(digest, templateDigest(template(new Vocabulary("concert", 3, roles), first.slots())));
        assertNotEquals(digest, templateDigest(template(vocabulary, List.of(
                new Slot("live-performance", LONGEST_SAVED_RANGE, PICTURE_AND_EMBEDDED_AUDIO, SOURCE_AUDIO_AT_UNITY), AUDIENCE))));
    }

    @Test void rejectsUnversionedUnknownAndInconsistentPolicies() {
        var vocabulary = new Vocabulary("concert", 2, List.of("live-performance"));
        assertThrows(IllegalArgumentException.class, () -> templateDigest(template(vocabulary, List.of(AUDIENCE))));
        assertThrows(IllegalArgumentException.class, () -> templateDigest(template(
                new Vocabulary("concert", 0, vocabulary.roles()), List.of(PERFORMANCE))));
        assertThrows(IllegalArgumentException.class, () -> templateDigest(template(vocabulary, List.of(
                new Slot("live-performance", EARLIEST_ON_REEL, PICTURE_ONLY, SOURCE_AUDIO_AT_UNITY)))));
        var large = IntStream.range(0, 100).mapToObj(i -> "role-" + i).toList();
        assertThrows(IllegalArgumentException.class, () -> templateDigest(template(new Vocabulary("concert", 2, large),
                large.stream().map(role -> new Slot(role, EARLIEST_ON_REEL, PICTURE_AND_EMBEDDED_AUDIO, SOURCE_AUDIO_AT_UNITY)).toList())));
    }

    @Test void savedTimelineStartAndExactDurationAreDifferentSelectionPolicies() {
        var earlier = clip("z", 1, 4);
        var later = clip("a", 5, 9);
        assertEquals(List.of(earlier, later), List.of(later, earlier).stream().sorted(order(EARLIEST_ON_REEL)).toList());
        assertEquals(List.of(later, earlier), List.of(earlier, later).stream().sorted(order(LONGEST_SAVED_RANGE)).toList());
        var sameDuration = clip("x", 40, 44);
        assertEquals(List.of(later, sameDuration), List.of(sameDuration, later).stream().sorted(order(LONGEST_SAVED_RANGE)).toList());
    }

    private static Definition template(Vocabulary vocabulary, List<Slot> slots) {
        return new Definition(SCHEMA, RECIPE, "concert-highlights", 1, vocabulary, slots);
    }

    private static TimelineClip clip(String id, int start, int end) {
        return new TimelineClip(id, "asset", "v", "artifact", "a".repeat(64),
                MediaTime.ofTicks(start, 1), MediaTime.ofTicks(end, 1), MediaTime.ZERO, MediaTime.ofTicks(end - start, 1),
                "MEDIA_STREAM", ConstantRateTemporalMapping.identity(), List.of(), VideoTransform.IDENTITY);
    }
}
