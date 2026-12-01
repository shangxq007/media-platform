package com.example.platform.timeline.app;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.platform.artifact.app.ArtifactSourcePinAuthority;
import com.example.platform.artifact.contract.ArtifactSourceFacts;
import com.example.platform.artifact.contract.ArtifactSourceFacts.DecodedCoverage;
import com.example.platform.artifact.contract.ArtifactSourceFacts.Kind;
import com.example.platform.artifact.contract.ArtifactSourceFacts.PlaybackInterval;
import com.example.platform.artifact.contract.ArtifactSourceFacts.Stream;
import com.example.platform.shared.digest.ContentDigest;
import com.example.platform.shared.identity.ArtifactId;
import com.example.platform.timeline.canonical.TrackType;
import com.example.platform.timeline.api.composition.TimelineVideoSourceInspection;
import com.example.platform.timeline.semantics.clip.MediaClip;
import com.example.platform.timeline.semantics.clip.MediaStreamSourceBinding;
import com.example.platform.media.domain.identity.MediaAssetId;
import com.example.platform.media.domain.stream.MediaStreamId;
import com.example.platform.shared.time.MediaTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Focused coverage of the Artifact-native source validation contract
 * (TIMELINE_SOURCE_VALIDATION_ARTIFACT_PIN_V1).
 */
class ArtifactPinTimelineSourceValidatorTest {

    private static final String TENANT = "tenant-1";
    private static final String PROJECT = "project-1";
    private static final String DIGEST = "a".repeat(64);
    private static final ArtifactId ARTIFACT = new ArtifactId("art-1");

    /** Records the requested pin so the test proves the validator delegates identity + digest. */
    private static final class RecordingAuthority implements ArtifactSourcePinAuthority {
        private final Outcome outcome;
        private final List<String> requests = new ArrayList<>();

        RecordingAuthority(Outcome outcome) {
            this.outcome = outcome;
        }

        @Override
        public PinResolution resolvePin(
                String tenantId, String projectId, ArtifactId artifactId, ContentDigest pinnedDigest) {
            requests.add(tenantId + "|" + projectId + "|" + artifactId.value() + "|"
                    + pinnedDigest.canonicalValue());
            return new PinResolution(outcome, artifactId, tenantId, projectId,
                    pinnedDigest.canonicalValue(), DIGEST, "VIDEO");
        }
    }

    private static ArtifactPinTimelineSourceValidator validator(ArtifactSourcePinAuthority authority) {
        return new ArtifactPinTimelineSourceValidator(authority, (tenant, project, id, digest) ->
                java.util.Optional.of(new com.example.platform.artifact.contract.ArtifactSourceFacts(
                        MediaTime.ofMillis(1000), List.of(new com.example.platform.artifact.contract.ArtifactSourceFacts.Stream(
                                "stream-1", com.example.platform.artifact.contract.ArtifactSourceFacts.Kind.VIDEO,
                                MediaTime.ofMillis(1000))))));
    }

    private static MediaStreamSourceBinding binding() {
        return new MediaStreamSourceBinding(
                new MediaAssetId("asset-1"),
                new MediaStreamId("stream-1"),
                ARTIFACT,
                ContentDigest.sha256(DIGEST),
                new MediaClip.TimeRange(MediaTime.ZERO, MediaTime.ofMillis(1_000)));
    }

    @Test
    void validWhenArtifactPinResolvesInScope() {
        var authority = new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED);
        var validator = validator(authority);

        var result = validator.validate(binding(), TENANT, PROJECT, TrackType.VIDEO);

        assertThat(result.valid()).isTrue();
        assertThat(result.violations()).isEmpty();
        assertThat(authority.requests)
                .containsExactly(TENANT + "|" + PROJECT + "|art-1|" + DIGEST);
    }

    @Test
    void rejectsMissingFactsOutOfBoundsAndWrongTrackKind() {
        var authority = new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED);
        var missing = new ArtifactPinTimelineSourceValidator(authority, (t, p, id, digest) -> java.util.Optional.empty());
        assertThat(missing.validate(binding(), TENANT, PROJECT, TrackType.VIDEO).valid()).isFalse();
        var tooLong = new MediaStreamSourceBinding(new MediaAssetId("asset-1"), new MediaStreamId("stream-1"),
                ARTIFACT, ContentDigest.sha256(DIGEST),
                new MediaClip.TimeRange(MediaTime.ZERO, MediaTime.ofMillis(1001)));
        var validator = validator(authority);
        assertThat(validator.validate(tooLong, TENANT, PROJECT, TrackType.VIDEO).valid()).isFalse();
        assertThat(validator.validate(binding(), TENANT, PROJECT, TrackType.AUDIO).valid()).isFalse();
    }

    @Test
    void routedVideoNeedsOneKnownEmbeddedAudioStreamCoveringTheSameSourceWindow() {
        var pin = new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED);
        var video = stream("stream-1", Kind.VIDEO, new PlaybackInterval(MediaTime.ZERO, MediaTime.ofMillis(2000)));
        for (int audioMillis : List.of(999, 1000, 1500)) {
            var duration = MediaTime.ofMillis(audioMillis);
            var audio = stream("audio", Kind.AUDIO, new PlaybackInterval(MediaTime.ZERO, duration));
            for (Integer count : java.util.Arrays.asList(null, 1, 2)) {
                var facts = new ArtifactSourceFacts(video.duration(), List.of(video, audio),
                        count == null ? null : new ArtifactSourceFacts.StreamCounts(1, count));
                var validator = new ArtifactPinTimelineSourceValidator(pin, (t,p,id,digest) -> java.util.Optional.of(facts));
                assertThat(validator.validateRoutedVideo(binding(), TENANT, PROJECT).valid())
                        .isEqualTo(Integer.valueOf(1).equals(count) && audioMillis >= 1000);
                assertThat(validator.validate(binding(), TENANT, PROJECT, TrackType.VIDEO).valid()).isTrue();
            }
        }
    }

    @Test
    void routedAudioUsesExactHalfOpenPlaybackCoverageNotStreamLength() {
        var pin = new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED);
        var video = stream("stream-1", Kind.VIDEO, span(0, 30));
        var end = MediaTime.ofTicks(1_393_024, 48_000);
        var interval = new ArtifactSourceFacts.PlaybackInterval(MediaTime.ofTicks(5, 1), end);
        var audio = stream("audio", Kind.AUDIO, interval);
        var facts = new ArtifactSourceFacts(video.duration(), List.of(video, audio), new ArtifactSourceFacts.StreamCounts(1, 1));
        var validator = new ArtifactPinTimelineSourceValidator(pin, (t,p,id,digest) -> java.util.Optional.of(facts));

        assertThat(validator.validateRoutedVideo(window(MediaTime.ofTicks(2, 1), MediaTime.ofTicks(23, 1)), TENANT, PROJECT)
                .violations()).singleElement().asString().contains("The first 3/1 s lack source audio.");
        assertThat(validator.validateRoutedVideo(window(MediaTime.ofTicks(6, 1), MediaTime.ofTicks(27, 1)), TENANT, PROJECT)
                .valid()).isTrue();
        assertThat(validator.validateRoutedVideo(window(interval.start(), end), TENANT, PROJECT).valid()).isTrue();
        var tick = MediaTime.ofTicks(1, 48_000);
        assertThat(validator.validateRoutedVideo(window(interval.start().subtract(tick), end), TENANT, PROJECT).valid()).isFalse();
        assertThat(validator.validateRoutedVideo(window(interval.start(), end.add(tick)), TENANT, PROJECT).valid()).isFalse();
    }

    @Test
    void doesNotAssumeZeroStartWhenCoverageStillCannotBeVerified() {
        var video = stream("stream-1", Kind.VIDEO, span(0, 3));
        var audio = new ArtifactSourceFacts.Stream("audio", ArtifactSourceFacts.Kind.AUDIO, MediaTime.ofTicks(3, 1));
        var facts = new ArtifactSourceFacts(video.duration(), List.of(video, audio), new ArtifactSourceFacts.StreamCounts(1, 1));
        var validator = new ArtifactPinTimelineSourceValidator(new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED),
                (t,p,id,digest) -> java.util.Optional.of(facts));
        assertThat(validator.validateRoutedVideo(binding(), TENANT, PROJECT).violations()).singleElement().asString()
                .contains("Source audio coverage could not be verified");
    }

    @Test
    void aVerifiedSecondVideoStreamBlocksAnOtherwiseCoveredInterview() {
        var picture = stream("stream-1", Kind.VIDEO, span(5, 30));
        var other = stream("stream-2", Kind.VIDEO, span(5, 30));
        var audio = stream("audio", Kind.AUDIO, span(0, 30));
        var interview = window(time(6), time(27));
        var pin = new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED);

        // Include an observed-but-untimed second stream as well as two timed streams.
        for (var streams : List.of(List.of(picture, other, audio), List.of(picture, audio))) {
            var facts = new ArtifactSourceFacts(time(30), streams, new ArtifactSourceFacts.StreamCounts(2, 1));
            var validator = new ArtifactPinTimelineSourceValidator(pin, (t,p,id,digest) -> java.util.Optional.of(facts));
            assertThat(validator.validate(interview, TENANT, PROJECT, TrackType.VIDEO).valid()).isTrue();
            assertThat(validator.validateRoutedVideo(interview, TENANT, PROJECT).violations())
                    .containsExactly("This source contains 2 video streams, but the current export path supports one video stream.");
        }
        var valid = routed(picture, audio);
        assertThat(valid.validateRoutedVideo(interview, TENANT, PROJECT).valid()).isTrue();
        var wrong = new MediaStreamSourceBinding(interview.mediaAssetId(), new MediaStreamId("stream-2"),
                interview.artifactId(), interview.contentDigest(), interview.sourceRange());
        assertThat(valid.validateRoutedVideo(wrong, TENANT, PROJECT).violations())
                .containsExactly("The selected video stream could not be verified for export.");
    }

    @Test
    void routedSourceRejectsOnlyIntervalsOverlappingTheMissingSamples() {
        var gapStart = MediaTime.ofTicks(480256, 48000);
        var gapEnd = MediaTime.ofTicks(576512, 48000);
        var video = stream("stream-1", Kind.VIDEO, span(0, 30));
        var audio = new Stream("audio", Kind.AUDIO, video.duration(), null, false, span(0, 30),
                new DecodedCoverage(List.of(new PlaybackInterval(MediaTime.ZERO, gapStart),
                        new PlaybackInterval(gapEnd, video.duration()))));
        var validator = routed(video, audio);
        assertThat(validator.validateRoutedVideo(window(time(6), time(27)), TENANT, PROJECT).violations())
                .containsExactly("Missing source audio [3752/375, 4504/375) s.");
        assertThat(validator.validateRoutedVideo(window(time(6), gapStart), TENANT, PROJECT).valid()).isTrue();
        assertThat(validator.validateRoutedVideo(window(gapEnd, time(27)), TENANT, PROJECT).valid()).isTrue();
        assertThat(validator.validateRoutedVideo(window(gapStart, gapEnd), TENANT, PROJECT).valid()).isFalse();
    }

    @Test
    void preflightReturnsStructuredGapAndTheVerifiedWindowsOnEitherSide() {
        var gapStart = MediaTime.ofTicks(480256, 48000);
        var gapEnd = MediaTime.ofTicks(576512, 48000);
        var picture = stream("stream-1", Kind.VIDEO, span(0, 30));
        var audio = new Stream("audio", Kind.AUDIO, time(30), null, false, span(0, 30),
                new DecodedCoverage(List.of(new PlaybackInterval(MediaTime.ZERO, gapStart),
                        new PlaybackInterval(gapEnd, time(30)))));
        var validator = routed(picture, audio);
        var read = validator.inspectVideoUse(window(time(6), time(27)), TENANT, PROJECT, true);
        assertThat(read.audioStreamId()).isEqualTo("audio");
        assertThat(read.videoStreamId()).isEqualTo("stream-1");
        assertThat(read.usable()).containsExactly(new TimelineVideoSourceInspection.SourceWindow(MediaTime.ZERO, gapStart),
                new TimelineVideoSourceInspection.SourceWindow(gapEnd, time(30)));
        assertThat(read.issue().streamKind()).isEqualTo("AUDIO");
        assertThat(read.issue().missing()).isEqualTo(new TimelineVideoSourceInspection.SourceWindow(gapStart, gapEnd));
        assertThat(validator.inspectVideoUse(window(gapEnd, time(27)), TENANT, PROJECT, true).issue()).isNull();
        assertThat(validator.inspectVideoUse(window(time(6), gapStart), TENANT, PROJECT, true).issue()).isNull();
        assertThat(validator.inspectVideoUse(window(time(6), time(27)), TENANT, PROJECT, false).issue()).isNull();
    }

    @Test
    void pictureOnlyPreflightDoesNotRequireAnAudioStreamOrAssumeEarlyVideoCoverage() {
        var picture = stream("stream-1", Kind.VIDEO, span(5, 30));
        var facts = new ArtifactSourceFacts(time(30), List.of(picture), new ArtifactSourceFacts.StreamCounts(1, 0));
        var validator = new ArtifactPinTimelineSourceValidator(new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED),
                (t,p,id,digest) -> java.util.Optional.of(facts));
        var allowed = validator.inspectVideoUse(window(time(6), time(27)), TENANT, PROJECT, false);
        assertThat(allowed.issue()).isNull();
        assertThat(allowed.audioStreamId()).isNull();
        assertThat(allowed.usable()).containsExactly(new TimelineVideoSourceInspection.SourceWindow(time(5), time(30)));
        assertThat(validator.inspectVideoUse(window(time(2), time(23)), TENANT, PROJECT, false).issue().missing())
                .isEqualTo(new TimelineVideoSourceInspection.SourceWindow(time(2), time(5)));
        assertThat(validator.inspectVideoUse(window(time(6), time(27)), TENANT, PROJECT, true).issue().streamKind()).isEqualTo("AUDIO");
    }

    @Test
    void latePictureUsesTheSameClockAsContinuousAudio() {
        var validator = routed(stream("stream-1", Kind.VIDEO, span(5, 30)), stream("audio", Kind.AUDIO, span(0, 30)));
        assertThat(validator.validateRoutedVideo(window(time(2), time(23)), TENANT, PROJECT).violations())
                .containsExactly("The first 3/1 s lack source picture. Missing source picture [2/1, 5/1) s.");
        assertThat(validator.validateRoutedVideo(window(time(6), time(27)), TENANT, PROJECT).valid()).isTrue();
        assertThat(validator.validateRoutedVideo(window(time(5), time(30)), TENANT, PROJECT).valid()).isTrue();
        assertThat(validator.validate(window(time(6), time(27)), TENANT, PROJECT, TrackType.VIDEO).valid()).isTrue();
    }

    private static ArtifactPinTimelineSourceValidator routed(Stream video, Stream audio) {
        var facts = new ArtifactSourceFacts(time(30), List.of(video, audio), new ArtifactSourceFacts.StreamCounts(1, 1));
        return new ArtifactPinTimelineSourceValidator(new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED),
                (t,p,id,digest) -> java.util.Optional.of(facts));
    }

    private static MediaTime time(int seconds) { return MediaTime.ofTicks(seconds, 1); }

    private static PlaybackInterval span(int start, int end) { return new PlaybackInterval(time(start), time(end)); }

    private static Stream stream(String id, Kind kind, PlaybackInterval span) {
        return new Stream(id, kind, span.end().subtract(span.start()), null, false, span,
                new DecodedCoverage(List.of(span)));
    }

    private static MediaStreamSourceBinding window(MediaTime start, MediaTime end) {
        var original = binding();
        return new MediaStreamSourceBinding(original.mediaAssetId(), original.mediaStreamId(), original.artifactId(),
                original.contentDigest(), new MediaClip.TimeRange(start, end));
    }

    @Test
    void unknownPinIsReportedAsSourceReferenceViolation() {
        var validator = validator(
                new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.UNKNOWN_ARTIFACT));

        var result = validator.validate(binding(), TENANT, PROJECT, TrackType.VIDEO);

        assertThat(result.valid()).isFalse();
        assertThat(result.violations()).hasSize(1);
        assertThat(result.violations().get(0)).contains("unknown").contains("art-1");
    }

    @Test
    void outOfScopePinIsReported() {
        var validator = validator(
                new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.OUT_OF_SCOPE));

        var result = validator.validate(binding(), TENANT, PROJECT, TrackType.VIDEO);

        assertThat(result.valid()).isFalse();
        assertThat(result.violations().get(0)).contains("outside target project scope");
    }

    @Test
    void unusablePinIsReported() {
        var validator = validator(
                new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.NOT_USABLE));

        var result = validator.validate(binding(), TENANT, PROJECT, TrackType.VIDEO);

        assertThat(result.valid()).isFalse();
        assertThat(result.violations().get(0)).contains("not usable");
    }

    @Test
    void digestMismatchIsReportedWithRecordedDigest() {
        var validator = validator(
                new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.PIN_MISMATCH));

        var result = validator.validate(binding(), TENANT, PROJECT, TrackType.VIDEO);

        assertThat(result.valid()).isFalse();
        assertThat(result.violations().get(0)).contains("content digest mismatch");
    }

    @Test
    void failsClosedWithoutScopeInsteadOfStructuralOnlyPass() {
        var authority = new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED);
        var validator = validator(authority);

        assertThat(validator.validate(binding()).valid()).isFalse();
        assertThat(validator.validate(binding(), null, PROJECT, TrackType.VIDEO).valid()).isFalse();
        assertThat(validator.validate(binding(), TENANT, " ", TrackType.VIDEO).valid()).isFalse();
        assertThat(authority.requests).isEmpty();
    }

    @Test
    void nullBindingIsRejected() {
        var validator = validator(
                new RecordingAuthority(ArtifactSourcePinAuthority.Outcome.RESOLVED));

        assertThat(validator.validate(null).valid()).isFalse();
        assertThat(validator.validate(null, TENANT, PROJECT, null).valid()).isFalse();
    }
}
