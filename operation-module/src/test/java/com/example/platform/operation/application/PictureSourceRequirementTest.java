package com.example.platform.operation.application;

import com.example.platform.audio.domain.mix.AudioMix;
import com.example.platform.shared.time.MediaTime;
import com.example.platform.timeline.canonical.TimelineClip;
import com.example.platform.timeline.canonical.TimelineDocument;
import com.example.platform.timeline.canonical.TimelineMetadata;
import com.example.platform.timeline.canonical.TimelineTrack;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.canonicalmodel.CanonicalTransition;
import com.example.platform.timeline.semantics.temporal.ConstantRateTemporalMapping;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PictureSourceRequirementTest {
    private static MediaTime t(String seconds) { return MediaTime.parse(seconds); }
    private final TimelineClip placement = new TimelineClip("outgoing", "asset", "s0", "asset", "a".repeat(64),
            t("3/4"), t("3/2"), t("3/8"), t("9/8"), "MEDIA_STREAM", ConstantRateTemporalMapping.identity());
    private final TimelineClip other = new TimelineClip("incoming", "other", "s0", "other", "b".repeat(64),
            t("3/2"), t("9/4"), t("0"), t("3/4"), "MEDIA_STREAM", ConstantRateTemporalMapping.identity());

    @Test void pairedWipeAndCutDissolveBothReadAnOutgoingHandle() {
        for (var transition : List.of(CanonicalTransition.cutWipe("wipe", "outgoing", "incoming", t("1/4")),
                CanonicalTransition.cutDissolve("dissolve", "outgoing", "incoming", t("1/4")))) {
            var resolved = PictureSourceRequirement.resolve(document(List.of(transition)), placement);
            assertEquals("[3/8, 9/8)", resolved.placement().display());
            assertEquals("[9/8, 11/8)", resolved.outgoingExtra().display());
            assertEquals("[3/8, 11/8)", resolved.required().display());
            assertEquals(List.of(resolved.outgoingExtra()), resolved.missingFrom(t("3/8"), t("9/8")));
            assertEquals(List.of(), resolved.missingFrom(t("1/4"), t("11/8")));
            assertEquals("[3/8, 1/2)", resolved.missingFrom(t("1/2"), t("1/1")).getFirst().display());
            assertEquals("[1/1, 11/8)", resolved.missingFrom(t("1/2"), t("1/1")).getLast().display());
            assertNull(PictureSourceRequirement.resolve(document(List.of(transition)), other).outgoingExtra());
        }
    }

    @Test void noTailForAnOverlapOrAnAudioTransition() {
        for (var transitions : List.of(List.<CanonicalTransition>of(),
                List.of(CanonicalTransition.crossDissolve("overlap", "outgoing", "incoming", t("1/4"))),
                List.of(CanonicalTransition.audioCrossfade("audio", "outgoing", "incoming", t("1/4"))))) {
            var resolved = PictureSourceRequirement.resolve(document(transitions), placement);
            assertNull(resolved.outgoingExtra());
            assertEquals(resolved.placement(), resolved.required());
            assertTrue(resolved.missingFrom(t("3/8"), t("9/8")).isEmpty());
        }
    }

    private TimelineDocument document(List<CanonicalTransition> transitions) {
        return new TimelineDocument(TimelineDocument.CURRENT_SCHEMA_VERSION,
                List.of(new TimelineTrack("picture", "Picture", TrackType.VIDEO, List.of(placement, other))),
                TimelineMetadata.empty(), AudioMix.EMPTY, List.of(), List.of(), transitions, List.of());
    }
}
